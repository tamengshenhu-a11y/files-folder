package su.afk.kemonos.storage.entity.pikpak.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.storage.entity.pikpak.PostArchiveEntity

@Dao
internal interface PostArchiveDao {

    @Query("SELECT * FROM post_archives WHERE unpacked = 0 ORDER BY recordedAtMs DESC")
    fun observePacked(): Flow<List<PostArchiveEntity>>

    /**
     * Есть ли у поста архив, оставшийся запакованным при более старом разборе.
     *
     * По нему и решается, брать ли пост заново: разбор с тех пор поумнел, и
     * второй заход может кончиться иначе. Запись текущего поколения означает
     * «этим разбором уже пробовали» — повторять нечего.
     */
    @Query(
        """
        SELECT COUNT(*) FROM post_archives
        WHERE postKey = :postKey AND unpacked = 0 AND unpackRevision < :revision
        """
    )
    suspend fun stalePackedCount(postKey: String, revision: Int): Int

    @Query("SELECT * FROM post_archives WHERE postKey = :postKey")
    suspend fun ofPost(postKey: String): List<PostArchiveEntity>

    @Query("SELECT COUNT(*) FROM post_archives WHERE unpacked = 0")
    suspend fun packedCount(): Int

    /** REPLACE: повторная попытка того же архива обновляет исход, а не плодит строки. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun record(items: List<PostArchiveEntity>)

    @Query("DELETE FROM post_archives WHERE postKey = :postKey")
    suspend fun forgetPost(postKey: String)

    @Query("DELETE FROM post_archives")
    suspend fun clear()
}
