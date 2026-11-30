package su.afk.kemonos.storage.entity.pikpak.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.storage.entity.pikpak.BulkFailureEntity

@Dao
internal interface BulkFailureDao {

    @Query("SELECT * FROM bulk_download_failures ORDER BY failedAtMs DESC")
    fun observeAll(): Flow<List<BulkFailureEntity>>

    /** REPLACE: повторная неудача того же поста обновляет причину, а не плодит строки. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun record(item: BulkFailureEntity)

    /**
     * Пост, про который источник уже ответил «файлов нет».
     *
     * Спрашивать снова — самая бесполезная нагрузка, какую можно на него
     * положить: ответ известен, а лимит в один запрос в секунду тратится.
     */
    @Query(
        """
        SELECT COUNT(*) FROM bulk_download_failures
        WHERE id = :id AND permanent = 1 AND failedAtMs >= :since
        """
    )
    suspend fun permanentCount(id: String, since: Long): Int

    /** Забыть автора — значит спросить источник о его постах заново. */
    @Query("DELETE FROM bulk_download_failures WHERE service = :service AND creatorName = :creatorName")
    suspend fun forgetCreator(service: String, creatorName: String)

    @Query("DELETE FROM bulk_download_failures WHERE id = :id")
    suspend fun forget(id: String)

    @Query("DELETE FROM bulk_download_failures")
    suspend fun clear()
}
