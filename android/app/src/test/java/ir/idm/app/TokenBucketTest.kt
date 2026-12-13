package ir.idm.app

import ir.idm.app.engine.TokenBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Time is fed in by hand, so the pacing is checked exactly - no stopwatch, no flakiness. */
class TokenBucketTest {

    @Test
    fun pacesTenMegabytesAtOneMegabytePerSecond() {
        val bucket = TokenBucket(bytesPerSecond = 1024L * 1024L)
        val chunk = 64 * 1024
        var nowNanos = 0L
        var sent = 0L
        repeat(160) {
            nowNanos += bucket.schedule(chunk, nowNanos)
            sent += chunk
        }

        assertEquals(10L * 1024L * 1024L, sent)
        val seconds = nowNanos / 1e9
        // 10 MB at 1 MB/s, minus the one-second burst: around 9s.
        assertTrue("paced ${"%.2f".format(seconds)}s for 10MB at 1MB/s", seconds in 8.0..10.5)
    }

    @Test
    fun zeroMeansNoLimit() {
        val bucket = TokenBucket(bytesPerSecond = 0L)
        assertEquals(0L, bucket.schedule(10 * 1024 * 1024, 0L))
        assertEquals(0L, bucket.schedule(10 * 1024 * 1024, 1_000_000_000L))
    }

    @Test
    fun theBurstIsFree() {
        val bucket = TokenBucket(bytesPerSecond = 1_000L)
        assertEquals(0L, bucket.schedule(900, 0L))
        assertTrue("the second 900 bytes must wait", bucket.schedule(900, 0L) > 0L)
    }
}
