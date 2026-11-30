package su.afk.kemonos.storage.entity.pikpak.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.storage.entity.pikpak.BulkQueueEntity

@Dao
internal interface BulkQueueDao {

    @Query("SELECT * FROM bulk_download_queue ORDER BY createdAtMs ASC")
    fun observeAll(): Flow<List<BulkQueueEntity>>

    @Query("SELECT * FROM bulk_download_queue ORDER BY createdAtMs ASC")
    suspend fun all(): List<BulkQueueEntity>

    /** IGNORE: повторная заявка на того же автора не двигает его в конец очереди. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(item: BulkQueueEntity): Long

    @Query("DELETE FROM bulk_download_queue WHERE `key` = :key")
    suspend fun remove(key: String)

    @Query("DELETE FROM bulk_download_queue")
    suspend fun clear()
}
