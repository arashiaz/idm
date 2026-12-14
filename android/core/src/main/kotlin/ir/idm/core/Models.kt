package ir.idm.core

/** Everything the engine learns from one probe request (Range: bytes=0-0). */
data class ProbeInfo(
    val originalUrl: String,
    val finalUrl: String,
    val contentLength: Long?,
    val acceptRanges: Boolean,
    val etag: String?,
    val lastModified: String?,
    val contentType: String?,
    val suggestedFileName: String?,
) {
    val validator: String?
        get() = etag ?: lastModified
}

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val bytesPerSecond: Double,
    val connections: Int,
    val chunksDone: Int,
    val chunksTotal: Int,
    val state: DownloadState = DownloadState.RUNNING,
) {
    val fraction: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { (downloadedBytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }

    val etaSeconds: Long?
        get() {
            val total = totalBytes ?: return null
            if (bytesPerSecond <= 1.0) return null
            return ((total - downloadedBytes) / bytesPerSecond).coerceAtLeast(0.0).toLong()
        }
}

enum class DownloadState { QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED }

data class DownloadResult(
    val state: DownloadState,
    val file: String,
    val bytesWritten: Long,
    val seconds: Double,
    val averageBytesPerSecond: Double,
    val peakConnections: Int,
    val resumedFrom: Long = 0,
    val fallbackReason: String? = null,
    /** SHA-256 of the finished file, computed once before it is published. */
    val sha256: String? = null,
    /** How many extra sources (mirrors) actually took part in this download. */
    val mirrorsUsed: Int = 0,
    /** HTTP requests spent on this download, probe included. */
    val requests: Int = 0,
)

/** Anything that can persist chunk offsets between runs (Room in the app). */
interface Journal {
    data class Entry(
        val url: String,
        val length: Long?,
        val validator: String?,
        val chunks: List<ChunkSnapshot>,
    )

    suspend fun load(url: String): Entry?

    suspend fun save(entry: Entry)

    suspend fun clear(url: String)
}

/** Journal used by tests and by "don't persist progress" mode. */
class InMemoryJournal : Journal {
    private val entries = mutableMapOf<String, Journal.Entry>()

    override suspend fun load(url: String): Journal.Entry? = entries[url]

    override suspend fun save(entry: Journal.Entry) {
        entries[entry.url] = entry
    }

    override suspend fun clear(url: String) {
        entries.remove(url)
    }
}

/** Thrown when the server refuses parallel connections (429/403/503). */
class ParallelRefusedException(
    message: String,
    val status: Int,
    val retryAfterSeconds: Long? = null,
) : java.io.IOException(message)

/** Thrown when the server ignored `Range` and answered 200 with the whole body. */
class RangeUnsupportedException(message: String) : java.io.IOException(message)
