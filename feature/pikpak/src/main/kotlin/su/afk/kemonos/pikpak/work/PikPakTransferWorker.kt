package su.afk.kemonos.pikpak.work

import android.content.Context
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import su.afk.kemonos.pikpak.data.local.LocalFile
import su.afk.kemonos.pikpak.data.local.LocalFileDownloader
import su.afk.kemonos.pikpak.data.local.PikPakCachePaths
import su.afk.kemonos.pikpak.data.oss.AliyunOssUploader
import su.afk.kemonos.pikpak.data.settings.PikPakSettingsStore
import su.afk.kemonos.pikpak.data.token.PikPakAuthExpiredException
import su.afk.kemonos.pikpak.domain.hash.Gcid
import su.afk.kemonos.pikpak.domain.path.PikPakPaths
import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.pikpak.domain.repository.PikPakCreateFileResult
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPostUploadRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import java.io.File
import java.io.IOException
import su.afk.kemonos.utils.DispatcherProvider

/**
 * Источника у задачи больше нет.
 *
 * Файлы из архивов не имеют ссылки в интернете: их источник — распакованная
 * копия в кэше, которую удаляют сразу после отдачи в облако. Когда такую
 * задачу пробуют повторить, качать нечего, и повторять бессмысленно —
 * восстановить её может только повторная массовая загрузка автора.
 */
internal class PikPakSourceGoneException(message: String) : IOException(message)

/**
 * Конвейер одного файла: скачать на устройство → посчитать GCID → отдать в PikPak.
 *
 * Стадия фиксируется в БД после каждого шага, поэтому перезапуск воркера
 * (потеря сети, убитый процесс) продолжает с середины, а не с нуля.
 */
@HiltWorker
internal class PikPakTransferWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val transfers: IPikPakTransfersRepository,
    private val downloader: LocalFileDownloader,
    private val driveRepository: IPikPakDriveRepository,
    private val ossUploader: AliyunOssUploader,
    private val settingsStore: PikPakSettingsStore,
    private val governor: PikPakConcurrencyGovernor,
    private val uploads: IPostUploadRepository,
    private val dispatchers: DispatcherProvider,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = coroutineScope {
        val transferId = inputData.getString(KEY_TRANSFER_ID)
            ?: return@coroutineScope Result.failure()

        val transfer = transfers.get(transferId) ?: return@coroutineScope Result.failure()
        if (transfer.status.isTerminal) return@coroutineScope Result.success()


        /**
         * Уведомление может быть запрещено пользователем — тогда работа просто
         * останется обычной фоновой, и терять из-за этого весь перенос незачем.
         */
        runCatching {
            setForeground(PikPakNotifications.foregroundInfo(applicationContext, transfer.fileName))
        }

        try {
            runTransfer(transfer = transfer, scope = this)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PikPakSourceGoneException) {
            /** Повтор не поможет: источника нет и не появится сам. */
            transfers.updateStatus(transferId, PikPakTransferStatus.FAILED, e.message)
            Result.failure()
        } catch (e: PikPakAuthExpiredException) {
            /** Повтор не поможет: пока пользователь не войдёт заново, будет то же самое. */
            transfers.updateStatus(transferId, PikPakTransferStatus.FAILED, e.message)
            Result.failure()
        } catch (e: Throwable) {
            /** Обрыв на полпути — сигнал, что параллельных потоков стало больше, чем тянет канал. */
            governor.reportFailure()

            val willRetry = runAttemptCount + 1 < MAX_ATTEMPTS

            /**
             * Пока WorkManager собирается повторить, задача остаётся в очереди —
             * показывать её как проваленную было бы враньём.
             */
            transfers.updateStatus(
                id = transferId,
                status = if (willRetry) PikPakTransferStatus.QUEUED else PikPakTransferStatus.FAILED,
                errorMessage = e.message,
            )

            if (willRetry) Result.retry() else Result.failure()
        }
    }

    private suspend fun runTransfer(transfer: PikPakTransfer, scope: CoroutineScope) {
        val settings = settingsStore.current()

        /**
         * Файл уже лежит в целевой папке — качать его на устройство незачем.
         * Проверка идёт до скачивания именно поэтому: посчитать GCID можно
         * только по байтам, а весь смысл в том, чтобы их не тянуть.
         */
        if (skipIfAlreadyUploaded(transfer)) return

        val local = existingLocalCopy(transfer)
            ?: run {
                /**
                 * Ссылка на кэш вместо адреса источника: загрузчик получил бы
                 * «Expected URL scheme 'http'» и три бессмысленных повтора.
                 */
                if (!transfer.sourceUrl.startsWith(HTTP_PREFIX)) {
                    throw PikPakSourceGoneException(
                        "Local source for '${transfer.fileName}' is gone; " +
                            "run the bulk download for this creator again"
                    )
                }

                downloadStage(transfer = transfer, keepLocalCopy = settings.keepLocalCopy, scope = scope)
            }

        uploadStage(transfer = transfer, local = local, scope = scope)

        transfers.updateStatus(transfer.id, PikPakTransferStatus.DONE)
        downloader.deleteIfTemporary(local)

        onPostFinished(transfer)
    }

    /**
     * Отмечает задачу выполненной, если одноимённый файл уже есть в папке
     * назначения.
     *
     * Сравниваем по имени внутри конкретной папки, а не по хэшу: хэш требует
     * файла на устройстве, а раскладка «сайт/автор» и так делает имя
     * уникальным в пределах папки.
     *
     * @return true, если работать дальше не нужно.
     */
    private suspend fun skipIfAlreadyUploaded(transfer: PikPakTransfer): Boolean {
        val parentId = driveRepository.findFolderPath(transfer.remotePath) ?: return false
        val existing = driveRepository.findFile(parentId = parentId, name = transfer.fileName)
            ?: return false

        val size = existing.sizeBytes ?: transfer.sizeBytes

        transfers.update(
            transfer.copy(
                status = PikPakTransferStatus.DONE,
                remoteFileId = existing.id ?: transfer.remoteFileId,
                /** Байты не передавались — для очереди это тот же случай, что и хэш-совпадение. */
                instantUpload = true,
                sizeBytes = size,
                progressBytes = size.coerceAtLeast(0L),
            )
        )
        return true
    }

    /**
     * Удаляет черновики поста, когда все его файлы ушли в облако.
     *
     * Пофайлового удаления не хватает: распакованные папки архивов и сама
     * папка поста иначе остаются в кэше навсегда.
     */
    private suspend fun onPostFinished(transfer: PikPakTransfer) {
        val postId = transfer.postId ?: return

        /**
         * Пост записывается выгруженным ровно один раз — когда до облака
         * доехал последний его файл.
         *
         * Это и есть та запись, на которую опирается пропуск при следующем
         * обходе: своё действие, а не догадка по чужим именам файлов.
         */
        if (transfers.isPostFullyUploaded(postId)) {
            val key = "${transfer.site.orEmpty()}:${transfer.service.orEmpty()}:$postId"
            val creatorKey =
                "${transfer.site.orEmpty()}:${transfer.service.orEmpty()}:${transfer.creatorName.orEmpty()}"

            runCatching { uploads.markDone(key, creatorKey, postId, FILE_COUNT_UNKNOWN) }
        }

        /**
         * Черновики поста нужны, пока хоть один его файл может быть повторён.
         *
         * Провалившийся перенос тоже считается: без скачанных байтов повтор
         * пойдёт за ними к источнику заново, а тот просил не частить.
         */
        if (transfers.pending().any { it.postId == postId }) return

        withContext(dispatchers.io) {
            PikPakCachePaths.postDrafts(applicationContext, postId).deleteRecursively()
        }
    }

    /**
     * Локальная копия от предыдущего запуска. Проверяем не только запись в БД,
     * но и сам файл: пользователь мог удалить его из «Загрузок».
     */
    private suspend fun existingLocalCopy(transfer: PikPakTransfer): LocalFile? {
        val uriString = transfer.localUri ?: return null
        if (transfer.sizeBytes <= 0L) return null

        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return null
        val readable = withContext(dispatchers.io) {
            runCatching { downloader.openStream(uri).use { it.read() } }.isSuccess
        }
        if (!readable) return null

        return LocalFile(
            uri = uri,
            sizeBytes = transfer.sizeBytes,
            mimeType = PikPakPaths.mimeTypeOf(transfer.fileName),
            displayName = transfer.fileName,
            /** Кэш лежит в приватной папке: file:// = временная копия. */
            temporary = uri.scheme == "file",
        )
    }

    private suspend fun downloadStage(
        transfer: PikPakTransfer,
        keepLocalCopy: Boolean,
        scope: CoroutineScope,
    ): LocalFile {
        transfers.updateStatus(transfer.id, PikPakTransferStatus.DOWNLOADING)

        val local = governor.withSlot(TransferStage.DOWNLOAD) {

            val startedAt = System.currentTimeMillis()

            val file = downloader.download(
                url = transfer.sourceUrl,
                fileName = transfer.fileName,
                subDir = transfer.remotePath,
                keepInDownloads = keepLocalCopy,
                onProgress = { bytesRead, totalBytes ->
                    scope.reportProgress(transfer.id, bytesRead, totalBytes)
                },
            )

            governor.report(
                bytes = file.sizeBytes,
                millis = System.currentTimeMillis() - startedAt,
            )
            file
        }

        transfers.update(
            transfer.copy(
                status = PikPakTransferStatus.DOWNLOADED,
                localUri = local.uri.toString(),
                sizeBytes = local.sizeBytes,
                progressBytes = local.sizeBytes,
            )
        )
        return local
    }

    private suspend fun uploadStage(
        transfer: PikPakTransfer,
        local: LocalFile,
        scope: CoroutineScope,
    ) {
        transfers.updateStatus(transfer.id, PikPakTransferStatus.UPLOADING)
        transfers.updateProgress(transfer.id, progressBytes = 0L, sizeBytes = local.sizeBytes)

        val gcid = transfer.gcid ?: withContext(dispatchers.io) {
            downloader.openStream(local.uri).use { Gcid.compute(it, local.sizeBytes) }
        }

        val parentId = driveRepository.ensureFolderPath(transfer.remotePath)

        val created = driveRepository.createFile(
            name = local.displayName,
            size = local.sizeBytes,
            gcid = gcid,
            parentId = parentId,
        )

        val base = transfer.copy(
            status = PikPakTransferStatus.UPLOADING,
            localUri = local.uri.toString(),
            sizeBytes = local.sizeBytes,
            gcid = gcid,
        )

        when (created) {
            is PikPakCreateFileResult.Instant -> transfers.update(
                base.copy(
                    progressBytes = local.sizeBytes,
                    remoteFileId = created.fileId,
                    instantUpload = true,
                )
            )

            is PikPakCreateFileResult.Resumable -> {
                transfers.update(
                    base.copy(
                        remoteFileId = created.fileId,
                        instantUpload = false,
                    )
                )

                governor.withSlot(TransferStage.UPLOAD) {

                    val startedAt = System.currentTimeMillis()

                    ossUploader.put(
                        credentials = created.credentials,
                        contentLength = local.sizeBytes,
                        mimeType = local.mimeType,
                        openStream = { downloader.openStream(local.uri) },
                        onProgress = { sent ->
                            scope.reportProgress(transfer.id, sent, local.sizeBytes)
                        },
                    )

                    governor.report(
                        bytes = local.sizeBytes,
                        millis = System.currentTimeMillis() - startedAt,
                    )
                }
            }
        }
    }

    /**
     * Прогресс приходит из не-suspend колбэков, поэтому запись в БД уходит
     * отдельной корутиной: блокировать поток, который льёт байты, нельзя.
     */
    private fun CoroutineScope.reportProgress(transferId: String, done: Long, total: Long) {
        launch {
            transfers.updateProgress(
                id = transferId,
                progressBytes = done,
                sizeBytes = total,
            )
        }
    }

    companion object {
        const val KEY_TRANSFER_ID = "pikpak_transfer_id"
        private const val MAX_ATTEMPTS = 3

        /**
         * Сколько файлов было в посте, воркер переноса не знает: он видит
         * только свой. Число хранится справочно, и на пропуск не влияет.
         */
        private const val FILE_COUNT_UNKNOWN = 0

        /** Всё, что не начинается с этого, скачать невозможно. */
        private const val HTTP_PREFIX = "http"
    }
}
