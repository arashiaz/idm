package ir.idm.app.net

import ir.idm.core.ParallelRefusedException
import ir.idm.core.ProbeInfo
import ir.idm.core.RangeUnsupportedException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/**
 * Thin OkHttp wrapper for the two operations the engine needs:
 * a one-byte probe (length / Range support / validators) and a byte-range stream.
 *
 * OkHttp handles redirects, TLS session reuse and connection pooling for us; the
 * `ConnectionPool` is shared by every worker, so a new chunk on an existing host
 * normally reuses a live socket instead of paying for a handshake.
 */
class HttpSource(
    private val client: OkHttpClient,
    private val userAgent: String = "idm-android/0.1",
) {

    private val counter = java.util.concurrent.atomic.AtomicInteger(0)

    /** HTTP requests this source has made (probes included); a health metric worth showing. */
    val requestCount: Int get() = counter.get()

    private fun count() {
        counter.incrementAndGet()
    }

    fun probe(url: String, headers: Map<String, String> = emptyMap()): ProbeInfo {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            // Never let a server gzip the body: Range offsets would be meaningless.
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-0")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .get()
            .build()

        count()
        client.newCall(request).execute().use { response ->
            if (response.code == 429 || response.code == 403 || response.code == 503) {
                throw ParallelRefusedException(
                    "probe refused with HTTP ${response.code}",
                    response.code,
                    retryAfter(response),
                )
            }
            if (!response.isSuccessful && response.code != 416) {
                throw IOException("probe failed with HTTP ${response.code}")
            }

            val contentRange = response.header("Content-Range")
            val ranged = response.code == 206 && contentRange != null
            val total = if (ranged) parseTotalLength(contentRange!!) else response.body?.contentLength()
            val finalUrl = response.request.url.toString()

            return ProbeInfo(
                originalUrl = url,
                finalUrl = finalUrl,
                contentLength = total?.takeIf { it >= 0 },
                // A 200 answer to "Range: bytes=0-0" means the server ignored Range,
                // whatever Accept-Ranges claims.
                acceptRanges = ranged,
                etag = response.header("ETag"),
                lastModified = response.header("Last-Modified"),
                contentType = response.header("Content-Type"),
                suggestedFileName = suggestFileName(response),
            )
        }
    }

    /** Opens a byte range. [end] is exclusive; null means "to the end of the file". */
    fun openRange(
        url: String,
        start: Long,
        end: Long?,
        headers: Map<String, String> = emptyMap(),
    ): RangeStream {
        val rangeHeader = if (end == null) "bytes=$start-" else "bytes=$start-${end - 1}"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")
            .header("Range", rangeHeader)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .get()
            .build()

        count()
        val response = client.newCall(request).execute()
        when {
            response.code == 206 -> return RangeStream(response)
            response.code == 200 -> {
                response.close()
                throw RangeUnsupportedException("server ignored Range for $rangeHeader")
            }
            response.code == 429 || response.code == 403 || response.code == 503 -> {
                val status = response.code
                val retryAfter = retryAfter(response)
                response.close()
                throw ParallelRefusedException(
                    "server refused parallel connection (HTTP $status)",
                    status,
                    retryAfter,
                )
            }
            else -> {
                val status = response.code
                response.close()
                throw IOException("range request failed with HTTP $status")
            }
        }
    }

    /**
     * Plain GET, no Range header.
     *
     * Needed because "server ignores Range" is a real case: answering 200 to a Range
     * request means the whole file arrives at offset 0, and the only correct reaction is
     * to stop pretending and stream it in one piece.
     */
    fun openStream(url: String, headers: Map<String, String> = emptyMap()): RangeStream {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .get()
            .build()

        count()
        val response = client.newCall(request).execute()
        when {
            response.isSuccessful -> return RangeStream(response)
            response.code == 429 || response.code == 403 || response.code == 503 -> {
                val status = response.code
                val retryAfter = retryAfter(response)
                response.close()
                throw ParallelRefusedException(
                    "server refused connection (HTTP $status)",
                    status,
                    retryAfter,
                )
            }
            else -> {
                val status = response.code
                response.close()
                throw IOException("request failed with HTTP $status")
            }
        }
    }

    private fun retryAfter(response: Response): Long? =
        response.header("Retry-After")?.trim()?.toLongOrNull()

    private fun parseTotalLength(contentRange: String): Long? {
        val total = contentRange.substringAfterLast('/', "").trim()
        return total.toLongOrNull()
    }

    private fun suggestFileName(response: Response): String? {
        val disposition = response.header("Content-Disposition").orEmpty()
        disposition.split(';').forEach { part ->
            val trimmed = part.trim()
            if (trimmed.startsWith("filename*=", ignoreCase = true)) {
                return trimmed.substringAfter("=").substringAfter("''").trim('"')
            }
            if (trimmed.startsWith("filename=", ignoreCase = true)) {
                return trimmed.substringAfter("=").trim('"')
            }
        }
        return response.request.url.pathSegments.lastOrNull()?.takeIf { it.isNotBlank() }
    }
}

class RangeStream(private val response: Response) : Closeable {
    val body: InputStream = response.body?.byteStream() ?: throw IOException("empty response body")

    override fun close() {
        response.close()
    }
}
