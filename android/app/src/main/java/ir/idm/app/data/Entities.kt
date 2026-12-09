package ir.idm.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val fileName: String,
    val mimeType: String = "application/octet-stream",
    /** Public location once the download is published (MediaStore on Q+, FileProvider below). */
    val uri: String? = null,
    val totalBytes: Long? = null,
    val downloadedBytes: Long = 0,
    val etag: String? = null,
    val state: String = "QUEUED",
    val connections: Int = 0,
    /** Measured after the run, so "was it fast?" is answered with data, not a feeling. */
    val averageBps: Double = 0.0,
    val peakConnections: Int = 0,
    val fallbackReason: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * One row per chunk. Together these rows are the resume journal: a killed process
 * can rebuild the exact byte map from them.
 */
@Entity(tableName = "chunks", primaryKeys = ["downloadId", "start"])
data class ChunkEntity(
    val downloadId: Long,
    val start: Long,
    val end: Long?,
    val progress: Long,
    val done: Boolean,
)
