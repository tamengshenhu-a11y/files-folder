package su.afk.kemonos.storage.repository.download

import su.afk.kemonos.storage.api.repository.download.IDeadSourceFilesRepository
import su.afk.kemonos.storage.entity.download.DeadSourceFileEntity
import su.afk.kemonos.storage.entity.download.dao.DeadSourceFilesDao
import javax.inject.Inject

internal class DeadSourceFilesRepository @Inject constructor(
    private val dao: DeadSourceFilesDao,
) : IDeadSourceFilesRepository {

    override suspend fun markDead(url: String, httpCode: Int) {
        if (url.isBlank()) return

        dao.record(
            listOf(
                DeadSourceFileEntity(
                    url = url,
                    httpCode = httpCode,
                    failedAtMs = System.currentTimeMillis(),
                )
            )
        )
    }

    override suspend fun deadAmong(urls: List<String>): Set<String> {
        if (urls.isEmpty()) return emptySet()
        return dao.deadAmong(urls).toSet()
    }

    override suspend fun count(): Int = dao.count()

    override suspend fun allUrls(): List<String> = dao.allUrls()

    override fun observeCount(): kotlinx.coroutines.flow.Flow<Int> = dao.observeCount()

    override suspend fun clear() = dao.clear()
}
