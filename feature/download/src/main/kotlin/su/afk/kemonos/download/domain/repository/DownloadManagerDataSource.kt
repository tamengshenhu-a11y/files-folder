package su.afk.kemonos.download.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import su.afk.kemonos.download.domain.model.DownloadManagerSnapshot

internal interface DownloadManagerDataSource {
    suspend fun querySnapshots(ids: List<Long>): Map<Long, DownloadManagerSnapshot>
    suspend fun remove(id: Long): Int

    /**
     * Номера загрузок, которые качаются, ждут старта или стоят на паузе, — у
     * обоих загрузчиков. Одним запросом по статусу: список загрузок бывает в
     * тысячи строк, а спрашивают об этом каждые полторы секунды.
     */
    suspend fun activeIds(): Set<Long> = emptySet()

    /**
     * Emits when a download is added, removed or changes its status, from
     * collection on. The system downloader tells nobody, so only the app's own
     * downloads are heard here; the tracked list hears the rest as they are added.
     */
    fun changes(): Flow<Unit> = emptyFlow()
}
