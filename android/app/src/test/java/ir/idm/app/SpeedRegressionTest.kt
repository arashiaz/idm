package ir.idm.app

import ir.idm.core.DownloadState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The one number the whole project exists for: on a server that limits each connection,
 * the adaptive engine must be several times faster than a single stream.
 *
 * Gate: at least 2x here (the acceptance criterion is 2.5x around a real network; CI
 * runners are noisy, so the automated gate is deliberately looser).
 */
class SpeedRegressionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val servers = mutableListOf<RangeServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
        servers.clear()
    }

    private fun timedDownload(maxConnections: Int, adaptive: Boolean, file: File): Double {
        val server = RangeServer(
            payload = payload,
            bytesPerSecondPerConnection = 512L * 1024L,
        ).apply { start() }
        servers += server
        val started = System.nanoTime()
        val result = runBlocking {
            testEngine(
                maxConnections = maxConnections,
                adaptive = adaptive,
                minChunkSize = 256L * 1024L,
            ).download(server.url(), file)
        }
        val seconds = (System.nanoTime() - started) / 1e9
        assertEquals(DownloadState.COMPLETED, result.state)
        return seconds
    }

    private val payload = payloadOf(3_000_000)

    @Test
    fun adaptiveBeatsASingleStream() {
        val folder = tmp.newFolder()
        val single = timedDownload(maxConnections = 1, adaptive = false, file = File(folder, "single.bin"))
        val adaptive = timedDownload(maxConnections = 8, adaptive = true, file = File(folder, "adaptive.bin"))

        val ratio = single / adaptive
        assertTrue(
            "adaptive ${"%.2f".format(adaptive)}s vs single ${"%.2f".format(single)}s (ratio ${"%.2f".format(ratio)})",
            ratio >= 2.0,
        )
    }
}
