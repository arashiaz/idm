package ir.idm.app

import ir.idm.app.engine.DiskProbe
import ir.idm.app.engine.InsufficientSpaceException
import ir.idm.core.DownloadState
import ir.idm.core.InMemoryJournal
import ir.idm.core.ParallelRefusedException
import kotlinx.coroutines.runBlocking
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
    }

    @Test
    fun aServerWithoutRangeSupportStillDownloads() {
        val server = newServer(configure = { honourRange = false })
        val destination = File(tmp.newFolder(), "plain.bin")

        val result = runBlocking { testEngine().download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertEquals(1, result.peakConnections)
        assertNull("a 200 probe is not a fallback, it is simply a single-stream server", result.fallbackReason)
        assertEquals(sha256Of(server.payload), result.sha256)
    }

    @Test
    fun aServerThatLiesAboutRangeFallsBackToASingleStream() {
        val server = newServer(configure = { lieAboutRange = true })
        val destination = File(tmp.newFolder(), "liar.bin")

        val result = runBlocking { testEngine().download(server.url(), destination) }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(server.payload, destination.readBytes())
        assertNotNull(result.fallbackReason)
        assertTrue(result.fallbackReason!!.contains("does not honour Range"))
        assertEquals(1, result.peakConnections)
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
