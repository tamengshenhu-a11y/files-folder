package su.afk.kemonos.storage.repository.pikpak

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.storage.entity.pikpak.dao.PikPakTransferDao
import su.afk.kemonos.storage.entity.pikpak.mapper.PikPakTransferMapper
import javax.inject.Inject

internal class PikPakTransfersRepository @Inject constructor(
    private val dao: PikPakTransferDao,
    private val mapper: PikPakTransferMapper,
) : IPikPakTransfersRepository {

    override fun observeAll(): Flow<List<PikPakTransfer>> =
        dao.observeAll().map { items -> items.map(mapper::toDomain) }

    override fun observeRecent(limit: Int): Flow<List<PikPakTransfer>> =
        dao.observeRecent(limit).map { items -> items.map(mapper::toDomain) }

    override fun observeActiveCount(): Flow<Int> =
        dao.observeActiveCount(TERMINAL_STATUSES)

    override fun observeStatusCounts(): Flow<Map<PikPakTransferStatus, Int>> =
        dao.observeStatusCounts().map { rows ->
            rows.mapNotNull { row ->
                val status = runCatching { PikPakTransferStatus.valueOf(row.status) }.getOrNull()
                status?.let { it to row.count }
            }.toMap()
        }

    override suspend fun get(id: String): PikPakTransfer? =
        dao.get(id)?.let(mapper::toDomain)

    override suspend fun enqueue(item: PikPakTransfer): Boolean {
        val inserted = dao.insertIfAbsent(mapper.toEntity(item))
        if (inserted != -1L) return true

        /**
         * Запись уже есть. Завершённую не трогаем — файл в PikPak уже лежит.
         * Провалившуюся возвращаем в очередь: это и есть «повторить».
         */
        val existing = dao.get(item.id) ?: return false
        val status = mapper.toDomain(existing).status
        if (status == PikPakTransferStatus.FAILED || status == PikPakTransferStatus.CANCELED) {
            dao.updateStatus(
                id = item.id,
                status = PikPakTransferStatus.QUEUED.name,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis(),
            )
            return true
        }
        return false
    }

    override suspend fun update(item: PikPakTransfer) {
        dao.update(mapper.toEntity(item.copy(updatedAtMs = System.currentTimeMillis())))
    }

    override suspend fun updateStatus(
        id: String,
        status: PikPakTransferStatus,
        errorMessage: String?,
    ) {
        dao.updateStatus(
            id = id,
            status = status.name,
            errorMessage = errorMessage,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    override suspend fun updateProgress(id: String, progressBytes: Long, sizeBytes: Long) {
        dao.updateProgress(
            id = id,
            progressBytes = progressBytes,
            sizeBytes = sizeBytes,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    override suspend fun pending(): List<PikPakTransfer> =
        dao.byStatus(PENDING_STATUSES).map(mapper::toDomain)

    override suspend fun byStatus(statuses: Set<PikPakTransferStatus>): List<PikPakTransfer> =
        dao.byStatus(statuses.map { it.name }).map(mapper::toDomain)

    override suspend fun isPostFullyUploaded(postId: String): Boolean {
        /** Пустой пост записывать в выгруженные нечестно: файлов у него не было. */
        if (dao.countForPost(postId) == 0) return false

        return dao.unfinishedCountForPost(
            postId = postId,
            doneStatus = PikPakTransferStatus.DONE.name,
        ) == 0
    }

    override suspend fun retryableCountForPost(postId: String): Int =
        dao.retryableCountForPost(
            postId = postId,
            /** Всё, кроме этих, может быть скачано или отдано ещё раз. */
            doneStatuses = listOf(
                PikPakTransferStatus.DONE.name,
                PikPakTransferStatus.CANCELED.name,
            ),
        )

    override suspend fun delete(id: String) = dao.delete(id)

    override suspend fun deleteByStatus(statuses: Set<PikPakTransferStatus>) {
        if (statuses.isEmpty()) return
        dao.deleteByStatus(statuses.map(PikPakTransferStatus::name))
    }
    private companion object {
        val TERMINAL_STATUSES = listOf(
            PikPakTransferStatus.DONE.name,
            PikPakTransferStatus.FAILED.name,
            PikPakTransferStatus.CANCELED.name,
        )
    }

}

/**
 * DOWNLOADING/UPLOADING тоже считаем незавершёнными: процесс мог быть убит
 * прямо посреди стадии, и в БД остался «бегущий» статус без живого воркера.
 */
private val PENDING_STATUSES: List<String> = listOf(
    PikPakTransferStatus.QUEUED,
    PikPakTransferStatus.DOWNLOADING,
    PikPakTransferStatus.DOWNLOADED,
    PikPakTransferStatus.UPLOADING,
).map(PikPakTransferStatus::name)
