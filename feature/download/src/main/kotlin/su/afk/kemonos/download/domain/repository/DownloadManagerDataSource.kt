package su.afk.kemonos.download.domain.repository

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
}
