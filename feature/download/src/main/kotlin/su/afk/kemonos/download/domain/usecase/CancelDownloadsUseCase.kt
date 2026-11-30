package su.afk.kemonos.download.domain.usecase

import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import javax.inject.Inject

/**
 * Снимает загрузки и убирает их из списка.
 *
 * Не помечает их как остановленные пользователем: такая пометка значит
 * «можно вернуть само», и отмена тогда тут же ставила те же файлы снова.
 * Новая постановка отсюда не вызывается.
 */
internal class CancelDownloadsUseCase @Inject constructor(
    private val downloadManagerDataSource: DownloadManagerDataSource,
    private val trackedDownloadsRepository: ITrackedDownloadsRepository,
) {
    suspend operator fun invoke(downloads: List<TrackedDownload>) {
        downloads.forEach { download ->
            runCatching { downloadManagerDataSource.remove(download.downloadId) }
            trackedDownloadsRepository.delete(download.downloadId)
        }
    }
}
