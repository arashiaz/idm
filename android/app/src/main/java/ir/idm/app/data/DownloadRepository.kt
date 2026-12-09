package ir.idm.app.data

import android.content.Context
import ir.idm.core.DownloadState
import ir.idm.core.Journal
import kotlinx.coroutines.flow.Flow
import java.io.File

class DownloadRepository(
    private val dao: DownloadDao,
    private val appContext: Context,
) {
    val downloads: Flow<List<DownloadEntity>> = dao.observeAll()

    suspend fun enqueue(url: String, fileName: String): Long =
        dao.insert(DownloadEntity(url = url, fileName = fileName, state = DownloadState.QUEUED.name))

    suspend fun find(id: Long): DownloadEntity? = dao.find(id)

    suspend fun markRunning(id: Long, totalBytes: Long?, etag: String?) {
        val current = dao.find(id) ?: return
        dao.update(current.copy(state = DownloadState.RUNNING.name, totalBytes = totalBytes, etag = etag, error = null, updatedAt = System.currentTimeMillis()))
    }

    suspend fun updateProgress(id: Long, downloaded: Long, totalBytes: Long?, connections: Int) {
        val current = dao.find(id) ?: return
        dao.update(current.copy(downloadedBytes = downloaded, totalBytes = totalBytes ?: current.totalBytes, connections = connections, updatedAt = System.currentTimeMillis()))
    }

    suspend fun markFinished(id: Long, state: DownloadState, downloaded: Long, error: String? = null) {
        val current = dao.find(id) ?: return
        dao.update(current.copy(state = state.name, downloadedBytes = downloaded, error = error, connections = 0, updatedAt = System.currentTimeMillis()))
    }

    suspend fun remove(id: Long) {
        dao.clearChunks(id)
        dao.delete(id)
    }

    fun journalFor(id: Long): Journal = RoomJournal(dao, id)

    fun downloadDir(): File = File(appContext.filesDir, "downloads").apply { mkdirs() }
}
