package ir.idm.app.engine

import kotlinx.coroutines.delay

/**
 * Pacing for the optional speed limit.
 *
 * The bucket never sleeps by itself: it returns how long the chunk that was just read
 * should wait, and the caller decides. That keeps the arithmetic testable with a virtual
 * clock (see `TokenBucketTest`) instead of a stopwatch.
 *
 * A single bucket is shared by every worker of one download, so the limit is a limit on
 * the whole transfer, not per connection.
 */
class TokenBucket(
    private val bytesPerSecond: Long,
    burstBytes: Long = bytesPerSecond,
) {
    private val burst: Double = burstBytes.coerceAtLeast(1L).toDouble()
    private var available: Double = burst
    private var lastNanos: Long = -1L

    /**
     * @return nanoseconds the caller should wait before reading more, 0 when it may go on.
     *
     * Synchronised because one bucket is shared by every worker of a download.
     */
    @Synchronized
    fun schedule(bytes: Int, nowNanos: Long): Long {
        if (bytesPerSecond <= 0L) return 0L
        if (lastNanos >= 0L) {
            val elapsedSeconds = (nowNanos - lastNanos).coerceAtLeast(0L) / 1e9
            available = (available + elapsedSeconds * bytesPerSecond).coerceAtMost(burst)
        }
        lastNanos = nowNanos
        available -= bytes
        if (available >= 0.0) return 0L
        return ((-available / bytesPerSecond) * 1e9).toLong().coerceAtLeast(1L)
    }
}

/**
 * Suspending face of [TokenBucket.schedule]: sleeps what the bucket asks for.
 *
 * Millisecond granularity, always rounded up: the bucket keeps the exact deficit, so the
 * rounding never accumulates into a faster-than-configured transfer.
 */
suspend fun TokenBucket.pace(bytes: Int, nowNanos: Long = System.nanoTime()) {
    val waitNanos = schedule(bytes, nowNanos)
    if (waitNanos <= 0L) return
    val waitMillis = (waitNanos + 999_999L) / 1_000_000L
    delay(waitMillis)
}
