package su.afk.kemonos.pikpak.work

import android.content.Context
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import su.afk.kemonos.pikpak.data.local.PikPakCacheHeadroom
import su.afk.kemonos.pikpak.data.local.PikPakCachePaths
import su.afk.kemonos.pikpak.data.local.PikPakCloudDownloader
import su.afk.kemonos.pikpak.data.local.ZipExtractResult
import su.afk.kemonos.pikpak.data.local.ZipExtractor
import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPostArchiveRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.storage.api.repository.pikpak.PostArchive
import su.afk.kemonos.pikpak.domain.path.PikPakPaths
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.download.UnpackRevision
import java.io.File
import kotlinx.coroutines.withContext

/**
 * Открывает архив, который уже лежит в облаке.
 *
 * Обычный путь — скачать у источника, распаковать, отдать содержимое — для
 * старых постов закрыт: файлов у источника больше нет, а архив есть, и лежит
 * запакованным, потому что в своё время пароль подобрать не удалось. Пароль
 * при этом никуда не делся: он в тексте поста, который источник отдаёт до сих
 * пор.
 *
 * Содержимое встаёт на место архива: `_02` превращается в `_02(001)`,
 * `_02(002)` и так далее. Соседние файлы не трогаются вовсе — восстановить их
 * неоткуда, и рисковать ими ради стройности нумерации нельзя.
 */
@HiltWorker
internal class PikPakUnpackWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val drive: IPikPakDriveRepository,
    private val cloudFiles: PikPakCloudDownloader,
    private val zipExtractor: ZipExtractor,
    private val transfers: IPikPakTransfersRepository,
    private val scheduler: PikPakTransferScheduler,
    private val archives: IPostArchiveRepository,
    private val headroom: PikPakCacheHeadroom,
    private val dispatchers: DispatcherProvider,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val fileId = inputData.getString(KEY_FILE_ID) ?: return Result.failure()
        val archiveName = inputData.getString(KEY_ARCHIVE_NAME) ?: return Result.failure()
        val remotePath = inputData.getString(KEY_REMOTE_PATH).orEmpty()
        val postId = inputData.getString(KEY_POST_ID).orEmpty()

        val workDir = PikPakCachePaths.postDrafts(applicationContext, "unpack_$fileId")

        return try {
            runCatching {
                setForeground(PikPakNotifications.foregroundInfo(applicationContext, archiveName))
            }

            unpack(
                fileId = fileId,
                archiveName = archiveName,
                remotePath = remotePath,
                postId = postId,
                workDir = workDir,
            )
        } catch (e: Throwable) {
            android.util.Log.w("KemonosBulk", "unpack failed '$archiveName'", e)
            withContext(dispatchers.io) { workDir.deleteRecursively() }

            if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    private suspend fun unpack(
        fileId: String,
        archiveName: String,
        remotePath: String,
        postId: String,
        workDir: File,
    ): Result {
        val link = drive.downloadLink(fileId)
        if (link.isNullOrBlank()) {
            android.util.Log.w("KemonosBulk", "no download link for '$archiveName'")

            /**
             * Повтор здесь считается наравне с прочими.
             *
             * Разбор помечен той же меткой, что и подготовка постов, и по ней
             * очередь понимает, что работа ещё идёт. Бесконечный повтор держал
             * бы автора в очереди до самого таймаута — каждый заход по новой.
             */
            return if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }

        /**
         * Текст поста — единственный источник пароля, и в Data он не помещается:
         * там предел в 10 КБ, а тело поста бывает и больше. Пропажа файла
         * задания — не повод записать «пароль не подошёл»: записи ставят на
         * архиве крест до следующего поколения разбора, а тут просто не из чего
         * было подбирать. Молча выходим, и следующий обход поставит заново.
         */
        val payload = PostPayloadStore.read(inputData.getString(KEY_PAYLOAD))
        if (payload == null) {
            android.util.Log.w("KemonosBulk", "unpack payload lost '$archiveName'")
            return Result.failure()
        }

        /**
         * Архив кладётся в тот же кэш, что и черновики постов, и предел у них
         * общий. Спрашивать его обязаны обе стороны: пока разбор качал мимо
         * предела, подготовка стояла перед ним — и место у неё забирал он же.
         */
        if (!headroom.await()) {
            android.util.Log.w("KemonosBulk", "drafts over the cap, unpack of '$archiveName' deferred")
            return if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }

        val archive = cloudFiles.download(url = link, fileName = archiveName, workDir = workDir)

        val passwords = listOfNotNull(payload.postText)
        val target = File(workDir, "out")

        val result = zipExtractor.extract(archive, target, passwords)

        /** Копия архива своё отслужила: дальше нужно только его содержимое. */
        withContext(dispatchers.io) { archive.delete() }

        when (result) {
            is ZipExtractResult.Success -> {
                android.util.Log.i(
                    "KemonosBulk",
                    "cloud zip unpacked: '$archiveName' -> ${result.files.size} files",
                )

                enqueueContents(result.files.map { it.file }, archiveName, remotePath, postId)

                /**
                 * Архив в облаке остаётся до лучших времён.
                 *
                 * Убирать его здесь означало убрать раньше, чем содержимое туда
                 * доехало: в очередь оно только поставлено. Оборвись выгрузка в
                 * этом промежутке — брать файлы было бы уже неоткуда, у
                 * источника их нет. Уберёт его следующий заход, когда увидит в
                 * папке все [entryCount] файлов.
                 */
                record(
                    archiveName = archiveName,
                    postId = postId,
                    unpacked = true,
                    candidates = passwords.size,
                    entryCount = result.files.size,
                )
            }

            is ZipExtractResult.PasswordNotFound -> {
                android.util.Log.w(
                    "KemonosBulk",
                    "cloud zip still locked: '$archiveName' (${result.candidates} candidates)",
                )

                /**
                 * Ноль кандидатов — это не «пароль не подошёл», а «пароля
                 * негде было взять»: текст поста до сюда не доехал. Записать
                 * такое значило бы закрыть архив от следующих попыток, когда
                 * текст появится.
                 */
                if (result.candidates > 0) {
                    record(archiveName, postId, unpacked = false, candidates = result.candidates)
                }
            }

            /**
             * Сорвавшаяся попытка — не «пароль не подошёл».
             *
             * Записать её значило бы поставить на архиве крест до следующего
             * поколения разбора из-за пропавшего файла или обрыва связи.
             * Поэтому сначала повторяем, и только исчерпав попытки — пишем.
             */
            is ZipExtractResult.Failed -> {
                android.util.Log.w(
                    "KemonosBulk",
                    "cloud zip failed: '$archiveName' — ${result.message}",
                )

                if (runAttemptCount + 1 < MAX_ATTEMPTS) {
                    withContext(dispatchers.io) { workDir.deleteRecursively() }
                    return Result.retry()
                }

                record(archiveName, postId, unpacked = false, candidates = passwords.size)
            }
        }

        PostPayloadStore.delete(inputData.getString(KEY_PAYLOAD))

        /** Не открылся — оставлять на устройстве нечего. */
        if (result !is ZipExtractResult.Success) withContext(dispatchers.io) { workDir.deleteRecursively() }

        /**
         * Каталог остаётся: извлечённые файлы ждут в нём своей очереди на
         * отдачу в облако — воркер переноса берёт их прямо отсюда.
         */
        return Result.success()
    }

    /**
     * Ставит содержимое в ту же очередь, что и всё остальное.
     *
     * Файлы уже на устройстве, поэтому воркер переноса сразу перейдёт к отдаче
     * в облако — качать нечего.
     */
    private suspend fun enqueueContents(
        files: List<File>,
        archiveName: String,
        remotePath: String,
        postId: String,
    ) {
        val site = inputData.getString(KEY_SITE).orEmpty()
        val service = inputData.getString(KEY_SERVICE).orEmpty()
        val now = System.currentTimeMillis()

        val archiveIndex = DownloadFileName.archiveIndexOf(archiveName) ?: 0

        files.forEachIndexed { index, file ->
            val fileName = DownloadFileName.archiveEntry(
                postIndex = inputData.getInt(KEY_POST_INDEX, 0).takeIf { it > 0 },
                published = inputData.getString(KEY_POST_PUBLISHED),
                title = inputData.getString(KEY_POST_TITLE),
                archiveIndex = archiveIndex,
                entryIndex = index + 1,
                originalName = file.name,
            )

            val transfer = PikPakTransfer(
                id = PikPakPaths.transferId(
                    siteSlug = site,
                    service = service,
                    postId = postId,
                    url = "$remotePath/$fileName",
                ),
                sourceUrl = file.toUri().toString(),
                fileName = fileName,
                remotePath = remotePath,
                site = site,
                service = service,
                creatorName = inputData.getString(KEY_CREATOR),
                postId = postId,
                postTitle = inputData.getString(KEY_POST_TITLE),
                status = PikPakTransferStatus.DOWNLOADED,
                localUri = file.toUri().toString(),
                sizeBytes = file.length(),
                progressBytes = file.length(),
                createdAtMs = now,
                updatedAtMs = now,
            )

            if (transfers.enqueue(transfer)) scheduler.schedule(transfer.id)
        }
    }

    private suspend fun record(
        archiveName: String,
        postId: String,
        unpacked: Boolean,
        candidates: Int,
        entryCount: Int = 0,
    ) {
        val site = inputData.getString(KEY_SITE).orEmpty()
        val service = inputData.getString(KEY_SERVICE).orEmpty()

        runCatching {
            archives.record(
                listOf(
                    PostArchive(
                        postKey = "$site:$service:$postId",
                        archiveName = archiveName,
                        creatorName = inputData.getString(KEY_CREATOR).orEmpty(),
                        postId = postId,
                        postTitle = inputData.getString(KEY_POST_TITLE).orEmpty(),
                        unpacked = unpacked,
                        candidates = candidates,
                        unpackRevision = UnpackRevision.CURRENT,
                        recordedAtMs = System.currentTimeMillis(),
                        entryCount = entryCount,
                    )
                )
            )
        }
    }

    companion object {
        const val KEY_FILE_ID = "unpack_file_id"
        const val KEY_ARCHIVE_NAME = "unpack_archive_name"
        const val KEY_REMOTE_PATH = "unpack_remote_path"
        const val KEY_POST_ID = "unpack_post_id"
        const val KEY_POST_INDEX = "unpack_post_index"
        const val KEY_POST_PUBLISHED = "unpack_post_published"
        const val KEY_POST_TITLE = "unpack_post_title"
        const val KEY_PAYLOAD = "unpack_payload"
        const val KEY_SITE = "unpack_site"
        const val KEY_SERVICE = "unpack_service"
        const val KEY_CREATOR = "unpack_creator"

        private const val MAX_ATTEMPTS = 3
    }
}
