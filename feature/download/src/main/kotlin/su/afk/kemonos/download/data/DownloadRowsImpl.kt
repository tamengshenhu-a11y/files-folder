package su.afk.kemonos.download.data

import su.afk.kemonos.download.api.DownloadRow
import su.afk.kemonos.download.api.IDownloadRows
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import javax.inject.Inject

/** Строки обоих загрузчиков для тех, кто доводит готовое до места. */
internal class DownloadRowsImpl @Inject constructor(
    private val source: DownloadManagerDataSource,
) : IDownloadRows {

    override suspend fun rows(ids: Collection<Long>): Map<Long, DownloadRow> {
        if (ids.isEmpty()) return emptyMap()
        return source.querySnapshots(ids.toList()).mapValues { (id, s) ->
            DownloadRow(
                id = id,
                status = s.status,
                reason = s.reason,
                localUri = s.localUri,
                bytesSoFar = s.bytesDownloaded,
                totalBytes = s.totalBytes,
                lastModifiedMs = s.lastModifiedMs ?: 0L,
            )
        }
    }
}
