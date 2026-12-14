package ir.idm.app

import ir.idm.app.engine.DiskProbe
import ir.idm.app.engine.InsufficientSpaceException
import ir.idm.core.DownloadState
import ir.idm.core.InMemoryJournal
import ir.idm.core.ParallelRefusedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Every scenario here is one the real world throws at a download manager, and each one
 * used to be verified only by watching the phone by hand.
 */
class EngineScenarioTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val servers = mutableListOf<RangeServer>()

    private fun partFile(destination: File): File =
        File(destination.parentFile, destination.name + ".part")

    /** Bytes already journaled, read from the resume journal itself. */
    private suspend fun journalProgress(journal: InMemoryJournal, url: String): Long =
        journal.load(url)?.chunks?.sumOf { it.progress - it.start } ?: 0L

    private fun describe(server: RangeServer): String =
        "requests=${server.requestCount.get()} probes=${server.probeCount.get()} " +
            "ranges=${server.servedRanges.get()} refused=${server.refusedCount.get()} " +
            "payload=${server.payload.size}"

    private fun downloadOrFail(engine: ir.idm.app.engine.DownloadEngine, server: RangeServer, dest: File) =
        runCatching { runBlocking { engine.download(server.url(), dest) } }
            .getOrElse {
                diag("download failed: ${it.javaClass.simpleName}: ${it.message} | ${describe(server)}")
                throw AssertionError("download failed (${it.javaClass.simpleName}: ${it.message}) ${describe(server)}", it)
            }

    private fun newServer(
        payload: ByteArray = payloadOf(300_000),
        configure: RangeServer.() -> Unit = {},
    ): RangeServer {
        val server = RangeServer(payload).apply(configure)
        server.start()
        servers += server
        return server
    }

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.stop() } }
        servers.clear()
    }

    @Test
    fun downloadsTheWholeFileOverRangeRequests() {
        val server = newServer()
        val destination = File(tmp.newFolder(), "file.bin")

        val result = runBlocking { testEngine().download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertEquals(server.payload.size.toLong(), result.bytesWritten)
        assertEquals(0L, result.resumedFrom)
        assertNull(result.fallbackReason)
        assertTrue("expected more than one connection, got ${result.peakConnections}", result.peakConnections >= 2)
        assertEquals(sha256Of(server.payload), result.sha256)
        assertTrue("expected at least a probe and one range, got ${result.requests}", result.requests >= 2)
    }

    @Test
    fun aServerWithoutRangeSupportStillDownloads() {
        val server = newServer(configure = { honourRange = false })
        val destination = File(tmp.newFolder(), "plain.bin")

        val result = downloadOrFail(testEngine(log = DiagLog), server, destination)

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertEquals(1, result.peakConnections)
        assertNull("a 200 probe is not a fallback: ${describe(server)}", result.fallbackReason)
        assertEquals(sha256Of(server.payload), result.sha256)
    }

    @Test
    fun aServerThatLiesAboutRangeFallsBackToASingleStream() {
        val server = newServer(configure = {
            honourRange = false
            lieAboutRange = true
        })
        val destination = File(tmp.newFolder(), "liar.bin")

        val result = downloadOrFail(testEngine(log = DiagLog), server, destination)

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertNotNull("expected a fallback reason, got none (${describe(server)})", result.fallbackReason)
        assertTrue(result.fallbackReason!!.contains("does not honour Range"))
        assertEquals(1, result.peakConnections)
        assertEquals(0, server.servedRanges.get())
    }

    @Test
    fun anUnknownLengthIsDownloadedUntilTheStreamEnds() {
        val server = newServer(payload = payloadOf(120_000), configure = { chunkedOnly = true })
        val destination = File(tmp.newFolder(), "chunked.bin")

        val result = runBlocking { testEngine().download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertEquals(1, result.peakConnections)
    }

    @Test
    fun resumesFromTheJournalAfterTheConnectionDies() {
        val server = newServer(configure = { truncateAfterBytes = 20_000 })
        val journal = InMemoryJournal()
        val destination = File(tmp.newFolder(), "resume.bin")

        val first = runCatching { runBlocking { testEngine(journal = journal).download(server.url(), destination) } }
        assertTrue("the first run must fail mid-stream", first.isFailure)
        assertNotNull("the journal must survive the failure", runBlocking { journal.load(server.url()) })

        server.truncateAfterBytes = null
        val result = runBlocking { testEngine(journal = journal, maxRetries = 2).download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertTrue("expected a resume, restarted from ${result.resumedFrom}", result.resumedFrom > 0)
        assertEquals(sha256Of(server.payload), result.sha256)
    }

    @Test
    fun cancellingKeepsTheJournalSoTheDownloadCanBeResumed() {
        val server = newServer(configure = { bytesPerSecondPerConnection = 128L * 1024L })
        val journal = InMemoryJournal()
        val destination = File(tmp.newFolder(), "paused.bin")
        val engine = testEngine(journal = journal)

        runBlocking {
            val job = launch(Dispatchers.IO) {
                runCatching { engine.download(server.url(), destination) }
            }
            withTimeout(20_000) {
                while (journalProgress(journal, server.url()) < 50_000L) delay(50)
            }
            engine.cancel()
            job.join()
        }

        assertNotNull("pausing must keep the journal", runBlocking { journal.load(server.url()) })
        assertTrue("the .part file must survive a pause", partFile(destination).exists())

        server.bytesPerSecondPerConnection = null
        val result = runBlocking { testEngine(journal = journal).download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertTrue("resume should reuse the paused bytes, got ${result.resumedFrom}", result.resumedFrom > 0)
        assertArrayEquals(server.payload, destination.readBytes())
    }

    @Test
    fun aChangedEtagThrowsThePartialFileAway() {
        val server = newServer(configure = { truncateAfterBytes = 20_000 })
        val journal = InMemoryJournal()
        val destination = File(tmp.newFolder(), "etag.bin")

        runCatching { runBlocking { testEngine(journal = journal).download(server.url(), destination) } }
        assertNotNull(runBlocking { journal.load(server.url()) })

        // Same length, different bytes, new validator: the old bytes are poison now.
        server.payload = payloadOf(300_000, seed = 7)
        server.etag = "\"v2\""
        server.truncateAfterBytes = null

        val result = runBlocking { testEngine(journal = journal, maxRetries = 2).download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertEquals(0L, result.resumedFrom)
        assertArrayEquals(server.payload, destination.readBytes())
    }

    @Test
    fun aRefusalWalksDownTheLadderAndFinishes() {
        val server = newServer(configure = { refuseNext(2) })
        val destination = File(tmp.newFolder(), "ladder.bin")

        val result = runBlocking { testEngine(maxConnections = 8).download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertEquals(2, server.refusedCount.get())
        assertNotNull(result.fallbackReason)
        assertTrue(result.fallbackReason!!.contains("refused"))
    }

    @Test
    fun aServerThatAlwaysRefusesFailsAfterTheLadder() {
        val server = newServer(configure = { refuseNext(1_000) })
        val destination = File(tmp.newFolder(), "refused.bin")

        val error = runCatching {
            runBlocking { testEngine(maxConnections = 8).download(server.url(), destination) }
        }.exceptionOrNull()

        assertTrue("expected a ParallelRefusedException, got $error", error is ParallelRefusedException)
        assertFalse(destination.exists())
    }

    @Test
    fun refusesToStartWhenTheDiskCannotHoldTheFile() {
        val server = newServer()
        val destination = File(tmp.newFolder(), "space.bin")

        val error = runCatching {
            runBlocking { testEngine(disk = DiskProbe { 1_000L }).download(server.url(), destination) }
        }.exceptionOrNull()

        assertTrue("expected InsufficientSpaceException, got $error", error is InsufficientSpaceException)
        val space = error as InsufficientSpaceException
        assertEquals(server.payload.size.toLong(), space.requiredBytes)
        assertEquals(1_000L, space.availableBytes)
        assertFalse(destination.exists())
    }
}
