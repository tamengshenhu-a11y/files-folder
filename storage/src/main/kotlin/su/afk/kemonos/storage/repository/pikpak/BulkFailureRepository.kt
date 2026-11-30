package su.afk.kemonos.storage.repository.pikpak

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.afk.kemonos.storage.api.repository.pikpak.BulkFailure
import su.afk.kemonos.storage.api.repository.pikpak.IBulkFailureRepository
import su.afk.kemonos.storage.entity.pikpak.BulkFailureEntity
import su.afk.kemonos.storage.entity.pikpak.dao.BulkFailureDao
import javax.inject.Inject

internal class BulkFailureRepository @Inject constructor(
    private val dao: BulkFailureDao,
) : IBulkFailureRepository {

    override fun observeAll(): Flow<List<BulkFailure>> =
        dao.observeAll().map { items -> items.map(::toDomain) }

    override suspend fun record(failure: BulkFailure) = dao.record(
        BulkFailureEntity(
            id = failure.id,
            service = failure.service,
            creatorName = failure.creatorName,
            postId = failure.postId,
            postTitle = failure.postTitle,
            reason = failure.reason,
            permanent = failure.permanent,
            failedAtMs = failure.failedAtMs,
        )
    )

    override suspend fun isPermanent(id: String): Boolean =
        dao.permanentCount(id, since = System.currentTimeMillis() - PERMANENT_TTL_MS) > 0

    override suspend fun forgetCreator(service: String, creatorName: String) =
        dao.forgetCreator(service = service, creatorName = creatorName)

    override suspend fun forget(id: String) = dao.forget(id)

    override suspend fun clear() = dao.clear()

    private companion object {
        /**
         * Сколько верить «файлов нет».
         *
         * Перебой у источника длится часы, не недели: пережить его запись
         * должна, а вот держать автора вне работы месяцами — уже вред. Раз в
         * этот срок пост спрашивают заново, и это недорого: таких постов у
         * автора единицы.
         */
        const val PERMANENT_TTL_MS = 7L * 24 * 60 * 60 * 1000
    }

    private fun toDomain(e: BulkFailureEntity) = BulkFailure(
        id = e.id,
        service = e.service,
        creatorName = e.creatorName,
        postId = e.postId,
        postTitle = e.postTitle,
        reason = e.reason,
        permanent = e.permanent,
        failedAtMs = e.failedAtMs,
    )
}
