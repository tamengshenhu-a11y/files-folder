package su.afk.kemonos.storage.entity.pikpak.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import su.afk.kemonos.storage.entity.pikpak.PostUploadEntity

@Dao
internal interface PostUploadDao {

    @Query("SELECT COUNT(*) FROM post_uploads WHERE id = :id")
    suspend fun count(id: String): Int

    @Query("SELECT COUNT(*) FROM post_uploads WHERE creatorKey = :creatorKey")
    suspend fun countForCreator(creatorKey: String): Int

    /** REPLACE: повторная выгрузка того же поста обновляет запись, а не плодит строки. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun record(item: PostUploadEntity)

    /** Забыть пост — значит взять его заново при следующем обходе. */
    @Query("DELETE FROM post_uploads WHERE id = :id")
    suspend fun forget(id: String)

    /** Забыть автора — значит обойти его ленту заново целиком. */
    @Query("DELETE FROM post_uploads WHERE creatorKey = :creatorKey")
    suspend fun forgetCreator(creatorKey: String)

    @Query("DELETE FROM post_uploads")
    suspend fun clear()
}
