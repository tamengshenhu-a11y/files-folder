package su.afk.kemonos.storage.entity.pikpak.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.storage.entity.pikpak.PikPakTransferEntity

@Dao
internal interface PikPakTransferDao {

    @Query("SELECT * FROM pikpak_transfers ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<PikPakTransferEntity>>

    @Query("SELECT * FROM pikpak_transfers ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<PikPakTransferEntity>>

    @Query("SELECT COUNT(*) FROM pikpak_transfers WHERE status NOT IN (:terminalStatuses)")
    fun observeActiveCount(terminalStatuses: List<String>): Flow<Int>

    @Query("SELECT status, COUNT(*) AS count FROM pikpak_transfers GROUP BY status")
    fun observeStatusCounts(): Flow<List<StatusCount>>

    @Query("SELECT * FROM pikpak_transfers WHERE id = :id")
    suspend fun get(id: String): PikPakTransferEntity?

    /** IGNORE, а не REPLACE: повтор не должен затирать уже сделанную работу. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(item: PikPakTransferEntity): Long

    @Update
    suspend fun update(item: PikPakTransferEntity)

    @Query(
        """
        UPDATE pikpak_transfers
        SET status = :status,
            errorMessage = :errorMessage,
            updatedAtMs = :updatedAtMs
        WHERE id = :id
        """
    )
    suspend fun updateStatus(
        id: String,
        status: String,
        errorMessage: String?,
        updatedAtMs: Long,
    )

    @Query(
        """
        UPDATE pikpak_transfers
        SET progressBytes = :progressBytes,
            sizeBytes = :sizeBytes,
            updatedAtMs = :updatedAtMs
        WHERE id = :id
        """
    )
    suspend fun updateProgress(
        id: String,
        progressBytes: Long,
        sizeBytes: Long,
        updatedAtMs: Long,
    )

    @Query("SELECT * FROM pikpak_transfers WHERE status IN (:statuses) ORDER BY createdAtMs ASC")
    suspend fun byStatus(statuses: List<String>): List<PikPakTransferEntity>

    @Query(
        """
        SELECT COUNT(*) FROM pikpak_transfers
        WHERE postId = :postId AND status NOT IN (:doneStatuses)
        """
    )
    suspend fun retryableCountForPost(postId: String, doneStatuses: List<String>): Int

    @Query("SELECT COUNT(*) FROM pikpak_transfers WHERE postId = :postId")
    suspend fun countForPost(postId: String): Int

    /**
     * Файлы поста, не доехавшие до облака: и те, что ещё в работе, и провалы.
     *
     * Ноль при непустом посте значит, что пост отработан целиком — только по
     * этому его и можно записать в выгруженные.
     */
    @Query(
        """
        SELECT COUNT(*) FROM pikpak_transfers
        WHERE postId = :postId AND status <> :doneStatus
        """
    )
    suspend fun unfinishedCountForPost(postId: String, doneStatus: String): Int

    @Query("DELETE FROM pikpak_transfers WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM pikpak_transfers WHERE status IN (:statuses)")
    suspend fun deleteByStatus(statuses: List<String>)
}

/** Строка ответа группировки по состоянию. */
internal data class StatusCount(
    val status: String,
    val count: Int,
)
