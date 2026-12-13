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
 * The speed limit on the whole transfer, not per connection: an unthrottled local server
 * would finish 2MB in milliseconds, so the only way this test passes on time is if the
 * shared token bucket is really pacing every worker.
 */
class SpeedLimitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val servers = mutableListOf<RangeServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.stop() } }
        servers.clear()
    }

    private fun timedDownload(limitBps: Long, file: File, payload: ByteArray): Double {
        val server = RangeServer(payload).apply { start() }
        servers += server
        val started = System.nanoTime()
        val result = runBlocking {
            testEngine(maxConnections = 4, speedLimitBps = limitBps).download(server.url(), file)
        }
        assertEquals(DownloadState.COMPLETED, result.state)
        assertArrayEquals(payload, file.readBytes())
        return (System.nanoTime() - started) / 1e9
    }

    @Test
    fun theLimitPacesTheWholeTransfer() {
        val payload = payloadOf(2_000_000)
        val folder = tmp.newFolder()

        // 2MB at 512KB/s is 4s; the bucket allows one second of burst first.
        val limited = timedDownload(limitBps = 512L * 1024L, file = File(folder, "limited.bin"), payload = payload)
        val unlimited = timedDownload(limitBps = 0L, file = File(folder, "free.bin"), payload = payload)

        assertTrue(
            "limited run took ${"%.2f".format(limited)}s, expected roughly 3s",
            limited in 2.0..6.0,
        )
        assertTrue(
            "unlimited ${"%.2f".format(unlimited)}s should be clearly faster than limited ${"%.2f".format(limited)}s",
            unlimited < limited / 1.8,
        )
    }
}
