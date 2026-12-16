package ir.idm.app.data

import android.content.Context
import ir.idm.core.DownloadState
import ir.idm.core.Journal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

class DownloadRepository(
    private val dao: DownloadDao,
    private val appContext: Context,
) {
    val downloads: Flow<List<DownloadEntity>> = dao.observeAll()

    /** downloadId -> its chunk plan, so the UI can show the pieces running in parallel. */
    val chunks: Flow<Map<Long, List<ChunkEntity>>> =
        dao.observeChunks().map { rows -> rows.groupBy { it.downloadId } }

    suspend fun enqueue(
        url: String,
        fileName: String,
        mimeType: String,
        mirrors: List<String> = emptyList(),
    ): Long =
        dao.insert(
            DownloadEntity(
                url = url,
                // A link without a usable name must not produce a nameless card.
                fileName = fileName.ifBlank { "download-${System.currentTimeMillis()}.bin" },
                mimeType = mimeType,
                state = DownloadState.QUEUED.name,
                mirrorUrls = mirrors.takeIf { it.isNotEmpty() }?.joinToString(" "),
            )
        )

    suspend fun find(id: Long): DownloadEntity? = dao.find(id)

    /** The queue, oldest first. */
    suspend fun queued(): List<DownloadEntity> = dao.byState(DownloadState.QUEUED.name)

    /** Put a paused/failed download back in the queue so the service will pick it up. */
    suspend fun markQueued(id: Long) {
        val current = dao.find(id) ?: return
        dao.update(
            current.copy(
                state = DownloadState.QUEUED.name,
                error = null,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun markRunning(id: Long, totalBytes: Long?, etag: String?) {
        val current = dao.find(id) ?: return
        val now = System.currentTimeMillis()
        dao.update(
            current.copy(
                state = DownloadState.RUNNING.name,
                totalBytes = totalBytes ?: current.totalBytes,
                etag = etag ?: current.etag,
                error = null,
                // A stale runningSince means the previous process died mid-run; its
                // last leg is unknowable, so start the clock fresh from here.
                startedAt = current.startedAt ?: now,
                runningSince = now,
                updatedAt = now,
            )
        )
    }

    /** Progress must never resurrect a finished/failed row. */
    suspend fun updateProgress(
        id: Long,
        downloaded: Long,
        totalBytes: Long?,
        connections: Int,
        bytesPerSecond: Double = 0.0,
    ) {
        val current = dao.find(id) ?: return
        if (current.state == DownloadState.COMPLETED.name || current.state == DownloadState.FAILED.name) return
        dao.update(
            current.copy(
                downloadedBytes = downloaded,
                totalBytes = totalBytes ?: current.totalBytes,
                connections = connections,
                liveBps = bytesPerSecond,
                // Belt and braces: a row can only be RUNNING with a clock.
                runningSince = current.runningSince ?: System.currentTimeMillis(),
                state = DownloadState.RUNNING.name,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun markFinished(
        id: Long,
        state: DownloadState,
        downloaded: Long,
        uri: String? = null,
        averageBps: Double = 0.0,
        peakConnections: Int = 0,
        fallbackReason: String? = null,
        error: String? = null,
        sha256: String? = null,
        mirrorsUsed: Int = 0,
        requests: Int = 0,
    ) {
        val current = dao.find(id) ?: return
        val now = System.currentTimeMillis()
        // Fold the run that just ended into the accumulated clock.
        val elapsed = current.elapsedMillis + (current.runningSince?.let { (now - it).coerceAtLeast(0) } ?: 0L)
        dao.update(
            current.copy(
                state = state.name,
                downloadedBytes = downloaded,
                uri = uri ?: current.uri,
                elapsedMillis = elapsed,
                runningSince = null,
                liveBps = 0.0,
                averageBps = averageBps,
                peakConnections = peakConnections,
                fallbackReason = fallbackReason,
                error = error,
                sha256 = sha256 ?: current.sha256,
                mirrorsUsed = mirrorsUsed,
                requests = requests,
                connections = 0,
                updatedAt = now,
            )
        )
        // Pause must keep the journal: it is exactly what resume needs.
        if (state != DownloadState.RUNNING && state != DownloadState.PAUSED) {
            dao.clearChunks(id)
        }
    }

    suspend fun remove(id: Long) {
        val download = dao.find(id)
        dao.clearChunks(id)
        dao.delete(id)
        if (download != null) {
            // Do not leave half-written files behind when the user removes a row.
            val base = File(downloadDir(), download.fileName)
            base.delete()
            File(base.parentFile, base.name + ".part").delete()
        }
    }

    /** Downloads that were parked by "Wi-Fi only" go back in the queue when Wi-Fi returns. */
    suspend fun requeueWaitingForWifi(isWaiting: (String?) -> Boolean): Int {
        val parked = dao.byState(DownloadState.PAUSED.name).filter { isWaiting(it.error) }
        parked.forEach { markQueued(it.id) }
        return parked.size
    }

    /** Sweeps rows that claim to be running when nothing is. Returns how many were rescued. */
    suspend fun recoverInterrupted(): Int =
        dao.pauseRunning(DownloadState.PAUSED.name, DownloadState.RUNNING.name)

    /** Rows that claim to be running but have no engine behind them (the real orphans). */
    suspend fun pauseRunningExcept(alive: Set<Long>): Int {
        val rows = dao.byState(DownloadState.RUNNING.name).filterNot { it.id in alive }
        rows.forEach { markFinished(it.id, DownloadState.PAUSED, it.downloadedBytes) }
        return rows.size
    }

    /** "Pause all": the queue is parked too, so nothing starts behind the user's back. */
    suspend fun pauseQueued(): Int {
        val queued = dao.byState(DownloadState.QUEUED.name)
        queued.forEach { markFinished(it.id, DownloadState.PAUSED, it.downloadedBytes) }
        return queued.size
    }

    /** "Resume all": everything that is parked goes back in the queue. */
    suspend fun requeueAllParked(): Int {
        val parked = dao.byStates(
            listOf(DownloadState.PAUSED.name, DownloadState.CANCELLED.name, DownloadState.FAILED.name),
        )
        parked.forEach { markQueued(it.id) }
        return parked.size
    }

    /** Clears the list of everything that is already over; published files stay where they are. */
    suspend fun removeFinished(): Int {
        val terminal = dao.byStates(
            listOf(
                DownloadState.COMPLETED.name,
                DownloadState.FAILED.name,
                DownloadState.CANCELLED.name,
            ),
        )
        terminal.forEach { remove(it.id) }
        return terminal.size
    }

    fun journalFor(id: Long): Journal = RoomJournal(dao, id)

    /** Private, resume-friendly working directory (the file is published on completion). */
    fun downloadDir(): File = File(appContext.filesDir, "downloads").apply { mkdirs() }
}
