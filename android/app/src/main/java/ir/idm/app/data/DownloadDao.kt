package ir.idm.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun find(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE state = :state ORDER BY createdAt")
    suspend fun byState(state: String): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE state IN (:states) ORDER BY createdAt")
    suspend fun byStates(states: List<String>): List<DownloadEntity>

    @Insert
    suspend fun insert(download: DownloadEntity): Long

    @Update
    suspend fun update(download: DownloadEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM chunks WHERE downloadId = :downloadId ORDER BY start")
    suspend fun chunks(downloadId: Long): List<ChunkEntity>

    /** Live map of every open download's chunk plan, used to draw the segmented bar. */
    @Query("SELECT * FROM chunks ORDER BY downloadId, start")
    fun observeChunks(): Flow<List<ChunkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChunks(chunks: List<ChunkEntity>)

    @Query("DELETE FROM chunks WHERE downloadId = :downloadId")
    suspend fun clearChunks(downloadId: Long)

    /**
     * Replace a download's chunk plan in one transaction: without this the observer sees a
     * delete followed by an insert and the segmented bar flickers twice a second.
     */
    @Transaction
    suspend fun replaceChunks(downloadId: Long, chunks: List<ChunkEntity>) {
        clearChunks(downloadId)
        if (chunks.isNotEmpty()) upsertChunks(chunks)
    }
}
