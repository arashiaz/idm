package ir.idm.app

import ir.idm.core.DownloadState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Multi-source downloads: the same file on several hosts, chunks spread over all of them.
 * One host is the common case; two are how you beat a per-connection cap.
 */
class MirrorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val servers = mutableListOf<RangeServer>()

    private fun newServer(
        payload: ByteArray,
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
    fun spreadsChunksOverTheMirror() {
        val payload = payloadOf(600_000)
        val primary = newServer(payload)
        val mirror = newServer(payload)
        val destination = File(tmp.newFolder(), "mirrored.bin")

        val result = runBlocking {
            testEngine(mirrors = listOf(mirror.url())).download(primary.url(), destination)
        }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(sha256Of(payload), result.sha256)
        assertEquals(1, result.mirrorsUsed)
        assertTrue("the mirror must serve some ranges", mirror.servedRanges.get() > 0)
        assertTrue("the primary must keep serving too", primary.servedRanges.get() > 0)
    }

    @Test
    fun aMirrorWithADifferentFileIsIgnored() {
        val payload = payloadOf(600_000)
        val primary = newServer(payload)
        val impostor = newServer(payloadOf(900_000, seed = 3))
        val destination = File(tmp.newFolder(), "impostor.bin")

        val result = runBlocking {
            testEngine(mirrors = listOf(impostor.url())).download(primary.url(), destination)
        }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(0, result.mirrorsUsed)
        assertEquals("the impostor must never be streamed from", 0, impostor.servedRanges.get())
    }

    @Test
    fun failsOverWhenTheMirrorBreaks() {
        val payload = payloadOf(600_000)
        val primary = newServer(payload)
        val broken = newServer(payload, configure = { failRanges = true })
        val destination = File(tmp.newFolder(), "failover.bin")

        val result = runBlocking {
            testEngine(mirrors = listOf(broken.url()), maxRetries = 2)
                .download(primary.url(), destination)
        }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(payload, destination.readBytes())
        assertTrue("we should have tried the broken mirror", broken.failedRanges.get() > 0)
    }

    @Test
    fun mirrorsAreIgnoredWhenTheServerHasNoRangeSupport() {
        val payload = payloadOf(300_000)
        val primary = newServer(payload, configure = { honourRange = false })
        val mirror = newServer(payload)
        val destination = File(tmp.newFolder(), "noranges.bin")

        val result = runBlocking {
            testEngine(mirrors = listOf(mirror.url())).download(primary.url(), destination)
        }

        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(0, result.mirrorsUsed)
    }
}
