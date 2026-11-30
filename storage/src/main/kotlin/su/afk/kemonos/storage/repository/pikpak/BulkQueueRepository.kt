package su.afk.kemonos.storage.repository.pikpak

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.afk.kemonos.storage.api.repository.pikpak.BulkQueueItem
import su.afk.kemonos.storage.api.repository.pikpak.IBulkQueueRepository
import su.afk.kemonos.storage.entity.pikpak.BulkQueueEntity
import su.afk.kemonos.storage.entity.pikpak.dao.BulkQueueDao
import javax.inject.Inject

internal class BulkQueueRepository @Inject constructor(
    private val dao: BulkQueueDao,
) : IBulkQueueRepository {

    override fun observeAll(): Flow<List<BulkQueueItem>> =
        dao.observeAll().map { items -> items.map(::toDomain) }

    override suspend fun all(): List<BulkQueueItem> = dao.all().map(::toDomain)

    override suspend fun add(item: BulkQueueItem): Boolean =
        dao.insertIfAbsent(toEntity(item)) != -1L

    override suspend fun remove(key: String) = dao.remove(key)

    override suspend fun clear() = dao.clear()

    private fun toDomain(e: BulkQueueEntity) = BulkQueueItem(
        key = e.key,
        service = e.service,
        creatorId = e.creatorId,
        creatorName = e.creatorName,
        zipFlat = e.zipFlat,
        createdAtMs = e.createdAtMs,
        tags = e.tags.split('\n').filter { it.isNotBlank() },
    )

    private fun toEntity(i: BulkQueueItem) = BulkQueueEntity(
        key = i.key,
        service = i.service,
        creatorId = i.creatorId,
        creatorName = i.creatorName,
        zipFlat = i.zipFlat,
        createdAtMs = i.createdAtMs,
        tags = i.tags.filter { it.isNotBlank() }.joinToString("\n"),
    )
}
