package ir.idm.app

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A file server that behaves like the servers this engine has to survive:
 * honest ones, liars, throttled ones, ones that cut the connection, and ones that
 * answer 429 when you open too many sockets.
 *
 * Everything is deterministic on purpose - no sleeps in tests, no network.
 */
class RangeServer(
    var payload: ByteArray,
    var etag: String = "\"v1\"",
    /** false: answer 200 with the whole file to every request. */
    var honourRange: Boolean = true,
    /** true with [honourRange] false: claim Range support in the probe, then ignore it. */
    var lieAboutRange: Boolean = false,
    /** Answer 200 + chunked encoding, so the client never learns the file length. */
    var chunkedOnly: Boolean = false,
    /** Truncate every range response after this many bytes, then close the socket. */
    var truncateAfterBytes: Int? = null,
    /** Answer every range request with HTTP 500, like a mirror that lost the file. */
    var failRanges: Boolean = false,
    /** Per-connection throughput cap, the way `tools/throttle_server.py` does it. */
    var bytesPerSecondPerConnection: Long? = null,
) : Dispatcher() {

    private val server = MockWebServer().apply { dispatcher = this@RangeServer }

    private val refusals = AtomicInteger(0)
    @Volatile private var refusalStatus: Int = 429
    @Volatile private var refusalRetryAfter: String? = "0"

    val requestCount = AtomicInteger(0)
    val probeCount = AtomicInteger(0)
    val refusedCount = AtomicInteger(0)
    val failedRanges = AtomicInteger(0)
    val servedRanges = AtomicInteger(0)

    /** Refuse the next [count] range requests (the probe always goes through). */
    fun refuseNext(count: Int, status: Int = 429, retryAfter: String? = "0") {
        refusalStatus = status
        refusalRetryAfter = retryAfter
        refusals.set(count)
    }

    fun start() = server.start()
    fun stop() = server.shutdown()
    fun url(path: String = "/file.bin"): String = server.url(path).toString()

    override fun dispatch(request: RecordedRequest): MockResponse {
        requestCount.incrementAndGet()
        val range = request.getHeader("Range")
        val isProbe = range != null && range.trim().startsWith("bytes=0-0")

        if (chunkedOnly) {
            return MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", etag)
                .setHeader("Content-Type", "application/octet-stream")
                .setChunkedBody(Buffer().write(payload), 8 * 1024)
        }

        if (isProbe) {
            probeCount.incrementAndGet()
            return if (honourRange || lieAboutRange) probeRanged() else fullBody()
        }

        if (refusals.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
            refusedCount.incrementAndGet()
            val refused = MockResponse().setResponseCode(refusalStatus)
            refusalRetryAfter?.let { refused.setHeader("Retry-After", it) }
            return refused
        }

        if (failRanges) {
            failedRanges.incrementAndGet()
            return MockResponse().setResponseCode(500)
        }

        if (!honourRange || range == null) return fullBody()

        val (start, endInclusive) = parseRange(range) ?: return fullBody()
        servedRanges.incrementAndGet()
        val wanted = endInclusive - start + 1
        val sent = truncateAfterBytes?.let { minOf(it.toLong(), wanted) }?.toInt() ?: wanted.toInt()
        val response = MockResponse()
            .setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-$endInclusive/${payload.size}")
            .setHeader("ETag", etag)
            .setHeader("Content-Type", "application/octet-stream")
            .setBody(Buffer().write(payload, start.toInt(), sent))
        if (sent < wanted) response.setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
        bytesPerSecondPerConnection?.let { response.throttleBody(it, 1, TimeUnit.SECONDS) }
        return response
    }

    private fun probeRanged(): MockResponse = MockResponse()
        .setResponseCode(206)
        .setHeader("Content-Range", "bytes 0-0/${payload.size}")
        .setHeader("ETag", etag)
        .setHeader("Content-Type", "application/octet-stream")
        .setBody(Buffer().write(payload, 0, 1))

    private fun fullBody(): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("ETag", etag)
        .setHeader("Content-Type", "application/octet-stream")
        .setBody(Buffer().write(payload))

    private fun parseRange(header: String): Pair<Long, Long>? {
        val spec = header.trim().removePrefix("bytes=").trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).toLongOrNull() ?: return null
        val tail = spec.substring(dash + 1)
        val last = payload.size.toLong() - 1
        val end = if (tail.isBlank()) last else tail.toLongOrNull() ?: return null
        val clamped = minOf(end, last)
        if (start < 0 || start > clamped) return null
        return start to clamped
    }
}
