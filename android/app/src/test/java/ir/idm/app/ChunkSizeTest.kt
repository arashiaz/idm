package ir.idm.app

import ir.idm.app.engine.chunkSizeFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chunk size is the difference between ~440 range requests and ~60 on a 100MB file, and
 * the measured server punished every extra request with latency.
 */
class ChunkSizeTest {

    private val configured = 256L * 1024L

    @Test
    fun smallFilesKeepTheFineGrainedPolicy() {
        assertEquals(64L * 1024L, chunkSizeFor(2L * 1024 * 1024, configured))
        assertEquals(configured, chunkSizeFor(20L * 1024 * 1024, configured))
    }

    @Test
    fun bigFilesGetBigChunks() {
        val hundredMegabytes = 100L * 1024 * 1024
        val chunk = chunkSizeFor(hundredMegabytes, configured)
        assertTrue("expected at least 1MB chunks, got ${chunk / 1024}KB", chunk >= 1024L * 1024L)
        assertTrue("expected at most ~64 chunks, got ${hundredMegabytes / chunk}", hundredMegabytes / chunk <= 70)
    }

    @Test
    fun hugeFilesDoNotBlowUpTheChunkSize() {
        assertEquals(8L * 1024 * 1024, chunkSizeFor(4L * 1024 * 1024 * 1024, configured))
    }

    @Test
    fun unknownLengthFallsBackToTheConfiguredValue() {
        assertEquals(configured, chunkSizeFor(null, configured))
    }
}
