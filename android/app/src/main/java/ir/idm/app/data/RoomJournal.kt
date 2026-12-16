package ir.idm.app.data

import ir.idm.core.ChunkSnapshot
import ir.idm.core.Journal

/** Room-backed resume journal: chunk offsets survive process death. */
class RoomJournal(
    private val dao: DownloadDao,
    private val downloadId: Long,
) : Journal {

    override suspend fun load(url: String): Journal.Entry? {
        val download = dao.find(downloadId) ?: return null
        // No URL comparison: a redirect rewrites the final URL while the bytes stay the same,
        // and comparing it threw away perfectly good progress. Length and validator still have
        // to match (ResumePolicy), which is what actually protects against a different file.
        val chunks = dao.chunks(downloadId)
        if (chunks.isEmpty()) return null
        return Journal.Entry(
            url = download.url,
            length = download.totalBytes,
            validator = download.etag,
            chunks = chunks.map { ChunkSnapshot(it.start, it.end, it.progress, it.done) },
        )
    }

    override suspend fun save(entry: Journal.Entry) {
        if (entry.chunks.isEmpty()) return
        dao.replaceChunks(
            downloadId,
            entry.chunks.map {
                ChunkEntity(
                    downloadId = downloadId,
                    start = it.start,
                    end = it.end,
                    progress = it.progress,
                    done = it.done,
                )
            },
        )
    }

    override suspend fun clear(url: String) {
        dao.clearChunks(downloadId)
    }
}
