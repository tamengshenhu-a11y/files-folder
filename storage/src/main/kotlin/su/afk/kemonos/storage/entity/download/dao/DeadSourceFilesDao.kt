package su.afk.kemonos.storage.entity.download.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.storage.entity.download.DeadSourceFileEntity

@Dao
internal interface DeadSourceFilesDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun record(items: List<DeadSourceFileEntity>)

    /**
     * Какие из этих ссылок уже списаны.
     *
     * Спрашивается списком, а не по одной: у поста их бывает три десятка, и
     * запрос на каждую вложенную ссылку стоил бы дороже самой проверки.
     */
    @Query("SELECT url FROM dead_source_files WHERE url IN (:urls)")
    suspend fun deadAmong(urls: List<String>): List<String>

    @Query("SELECT COUNT(*) FROM dead_source_files")
    suspend fun count(): Int

    @Query("SELECT url FROM dead_source_files")
    suspend fun allUrls(): List<String>

    @Query("SELECT COUNT(*) FROM dead_source_files")
    fun observeCount(): Flow<Int>

    @Query("DELETE FROM dead_source_files")
    suspend fun clear()
}
