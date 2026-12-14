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
    /** Wall clock of the first real run; null while still queued. */
    val startedAt: Long? = null,
    /** Wall clock of the run in progress; null when nothing is running. */
    val runningSince: Long? = null,
    /** Active download time accumulated over runs, so pause/resume does not lose the clock. */
    val elapsedMillis: Long = 0,
    /** Speed from the most recent progress tick (the average is only known at the end). */
    val liveBps: Double = 0.0,
    val error: String? = null,
    /** SHA-256 of the finished file; null while unfinished or when verification is off. */
    val sha256: String? = null,
    /** Extra URLs for the same file, space separated; null when there are none. */
    val mirrorUrls: String? = null,
    /** How many mirrors actually took part in the finished download. */
    val mirrorsUsed: Int = 0,
    /** HTTP requests the finished download spent, probe included. */
    val requests: Int = 0,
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
