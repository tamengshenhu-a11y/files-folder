package su.afk.kemonos.pikpak.work

import android.content.Context
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import su.afk.kemonos.pikpak.data.local.LocalDownloadException
import su.afk.kemonos.pikpak.data.local.PikPakCachePaths
import su.afk.kemonos.pikpak.data.local.PikPakCacheHeadroom
import su.afk.kemonos.pikpak.data.local.sizeBytes
import su.afk.kemonos.pikpak.data.local.LocalFileDownloader
import su.afk.kemonos.pikpak.domain.useCase.PostAlreadyInCloud
import su.afk.kemonos.pikpak.data.settings.PikPakSettingsStore
import su.afk.kemonos.pikpak.domain.path.PikPakPaths
import su.afk.kemonos.pikpak.domain.useCase.ArchiveOutcome
import su.afk.kemonos.pikpak.domain.useCase.DownloadedFile
import su.afk.kemonos.pikpak.domain.useCase.PreparePostFiles
import su.afk.kemonos.storage.api.repository.pikpak.BulkFailure
import su.afk.kemonos.storage.api.repository.pikpak.IBulkFailureRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPostArchiveRepository
import su.afk.kemonos.storage.api.repository.pikpak.PostArchive
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.UnpackRevision
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import java.io.File

/**
 * Первая стадия поста: скачать все его файлы, распаковать архивы и присвоить
 * итоговые имена.
 *
 * Отдельная стадия нужна из-за правил нумерации: номер файла, лежащего рядом
 * с архивом, зависит от того, что оказалось внутри архива, поэтому назвать
 * хоть что-то можно только когда скачан весь пост. Посты при этом друг друга
 * не ждут — каждый готовится своим воркером.
 */
/**
 * Пост, из которого не удалось забрать ни одного файла.
 *
 * @param permanent источник ответил, что файлов нет: повторять нечего.
 */
internal class PostYieldedNothingException(
    message: String,
    val permanent: Boolean,
) : java.io.IOException(message)

@HiltWorker
internal class PikPakPostPrepareWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val downloader: LocalFileDownloader,
    private val preparePostFiles: PreparePostFiles,
    private val transfers: IPikPakTransfersRepository,
    private val scheduler: PikPakTransferScheduler,
    private val settingsStore: PikPakSettingsStore,
    private val alreadyInCloud: PostAlreadyInCloud,
    private val governor: PikPakConcurrencyGovernor,
    private val progress: IBulkDownloadProgress,
    private val failures: IBulkFailureRepository,
    private val archives: IPostArchiveRepository,
    private val headroom: PikPakCacheHeadroom,
    private val dispatchers: DispatcherProvider,
) : CoroutineWorker(appContext, params) {

    /** Список файлов едет через Data строкой: свой Gson дешевле, чем граф DI. */
    private val gson = Gson()

    /**
     * Сколько файлов поста уже учтено полосой прогресса.
     *
     * Считается атомарно: файлы поста качаются параллельно, и отчитывается
     * каждый сам за себя. Остаток дописывается на выходе — тогда пост закрыт
     * для полосы ровно один раз, чем бы он ни кончился.
     */
    private val reported = java.util.concurrent.atomic.AtomicInteger()

    override suspend fun doWork(): Result {
        /**
         * Любой окончательный исход обязан двинуть полосу: пропущенный пост
         * иначе навсегда остаётся в знаменателе, и прогресс застревает перед 100%.
         */
        val postId = inputData.getString(KEY_POST_ID)
            ?: return Result.failure()

        val payloadPath = inputData.getString(KEY_PAYLOAD)
        val payload = withContext(dispatchers.io) { PostPayloadStore.read(payloadPath) }
            ?: return Result.failure().also {
                android.util.Log.w("KemonosBulk", "payload missing for post=$postId")
            }

        val sources = payload.files

        android.util.Log.i("KemonosBulk", "prepare start post=$postId files=${sources.size}")

        if (sources.isEmpty()) {
            withContext(dispatchers.io) { PostPayloadStore.delete(payloadPath) }
            return Result.success()
        }

        val settings = settingsStore.current()

        /**
         * Пост, который уже лежит в облаке, качать незачем.
         *
         * Проверка идёт до первого байта: имя файла целиком известно только
         * после распаковки архивов, но его начало — номер поста, дата и
         * заголовок — известно сразу, и по нему пост опознаётся в папке.
         */
        val remotePath = inputData.getString(KEY_REMOTE_PATH).orEmpty()
        val skip = !settings.localOnly && alreadyInCloud(
            remotePath = remotePath,
            postIndex = inputData.getInt(KEY_POST_INDEX, 0).takeIf { it > 0 },
            published = inputData.getString(KEY_POST_PUBLISHED),
            title = inputData.getString(KEY_POST_TITLE),
            sourceCount = sources.size,
        )

        if (skip) {
            android.util.Log.i("KemonosBulk", "prepare skipped post=$postId, already in cloud")

            withContext(dispatchers.io) { PostPayloadStore.delete(payloadPath) }
            return Result.success().also { reportRest(sources.size) }
        }

        /** Тот же каталог, куда пишет загрузчик: иначе уборка не найдёт скачанное. */
        val workDir = PikPakCachePaths.postDrafts(applicationContext, postId)

        return try {
            /**
             * Один пост занимает слот подготовки целиком: иначе сотни воркеров
             * разом разворачивают свои файлы и встают в очередь за одними слотами.
             */
            /** По каждому неудавшемуся файлу: «источник ответил, что его нет». */
            val failures = mutableListOf<Boolean>()

            /**
             * Подготовка бежит впереди выгрузки, и черновики копятся: пока
             * файлы поста ждут своей очереди в облако, их байты лежат на
             * устройстве. Предел не даёт кэшу занять его целиком.
             */
            /**
             * Места так и нет — уходим по-хорошему, а не под нож системы.
             *
             * Ожидание внутри воркера дольше его же окна выполнения означало,
             * что система убивала его на середине: попытка сгорала впустую,
             * и так по кругу. Повтор с задержкой возвращает воркер тогда,
             * когда выгрузка успела разобрать кэш.
             */
            if (!headroom.await()) {
                /**
                 * Повторять бесконечно тоже нельзя.
                 *
                 * Незавершённая работа держит автора в очереди, и пост,
                 * уходящий в повтор раз за разом, останавливает его так же
                 * надёжно, как остановленный системой. Через положенное число
                 * попыток пост выбывает — не сломанный, а отложенный: запись
                 * непостоянная, и следующий заход возьмёт его снова.
                 */
                val willRetry = runAttemptCount + 1 < MAX_ATTEMPTS

                android.util.Log.w(
                    "KemonosBulk",
                    "drafts over the cap, post=$postId ${if (willRetry) "deferred" else "left for the next run"}",
                )

                if (!willRetry) {
                    recordFailure(
                        postId = postId,
                        reason = "drafts over the cache cap",
                        permanent = false,
                    )
                    withContext(dispatchers.io) { PostPayloadStore.delete(payloadPath) }
                    reportRest(sources.size)
                }

                return if (willRetry) Result.retry() else Result.failure()
            }

            val downloaded = governor.withSlot(TransferStage.PREPARE) {
                /** Уведомление может быть запрещено — тогда работа останется фоновой. */
                runCatching {
                    setForeground(
                        PikPakNotifications.foregroundInfo(
                            applicationContext,
                            inputData.getString(KEY_POST_TITLE).orEmpty(),
                        )
                    )
                }

                downloadAll(sources = sources, workDir = workDir, failures = failures)
            }

            /**
             * Ни одного файла из поста, в котором они были.
             *
             * Раньше такой пост тихо считался обработанным: полоса шла дальше,
             * а в облаке не появлялось ничего. Пропажа свежих постов выглядела
             * именно так. Ошибка даёт воркеру повторить попытку, а если и она
             * не поможет — оставляет след, по которому пост можно найти.
             */
            if (downloaded.isEmpty()) {
                throw PostYieldedNothingException(
                    message = "post=$postId '${inputData.getString(KEY_POST_TITLE).orEmpty()}' " +
                        "had ${sources.size} files and none could be downloaded",
                    /** Все до одного ответили «нет такого файла» — повторять нечего. */
                    permanent = failures.isNotEmpty() && failures.all { it },
                )
            }

            val prepared = preparePostFiles.prepare(
                downloaded = downloaded,
                postIndex = inputData.getInt(KEY_POST_INDEX, 0).takeIf { it > 0 },
                published = inputData.getString(KEY_POST_PUBLISHED),
                postTitle = inputData.getString(KEY_POST_TITLE),
                postText = payload.postText,
                workDir = workDir,
                flat = settings.zipFlat,
            )

            recordArchives(postId = postId, outcomes = prepared.archives)

            /**
             * Локальная копия кладётся здесь, а не на скачивании: до нумерации
             * не известно ни итоговое имя, ни папка распакованного архива.
             */
            if (settings.keepLocalCopy) {
                publishLocalCopies(prepared.files)
            }

            android.util.Log.i(
                "KemonosBulk",
                "prepare done post=$postId requested=${sources.size} " +
                    "downloaded=${downloaded.size} prepared=${prepared.files.size}",
            )

            enqueueTransfers(prepared.files, postId = postId)

            /** Отдавать в облако нечего: черновики больше не нужны. */
            if (settings.localOnly) {
                withContext(dispatchers.io) { workDir.deleteRecursively() }
            }

            /** Задание отработано: держать его текст в кэше больше незачем. */
            withContext(dispatchers.io) { PostPayloadStore.delete(payloadPath) }

            reportRest(sources.size)

            Result.success()
        } catch (e: CancellationException) {
            /**
             * Снятый воркер тоже уносит за собой скачанное.
             *
             * Отмену и остановку системой пост не переживает — при следующем
             * заходе он качается заново, — а его черновики оставались в кэше
             * навсегда: пара сотен снятых постов набирала десятки гигабайт.
             */
            withContext(dispatchers.io) { workDir.deleteRecursively() }
            throw e
        } catch (e: PostYieldedNothingException) {
            android.util.Log.w("KemonosBulk", "prepare failed post=$postId", e)
            withContext(dispatchers.io) { workDir.deleteRecursively() }

            /**
             * Повторять «файла нет» незачем: каждая попытка ждёт всё дольше, а
             * полоса прогресса стоит на последних процентах, пока они идут.
             */
            val willRetry = !e.permanent && runAttemptCount + 1 < MAX_ATTEMPTS
            if (!willRetry) {
                /** След остаётся в приложении: в логе его никто не найдёт. */
                recordFailure(postId = postId, reason = e.message.orEmpty(), permanent = e.permanent)

                withContext(dispatchers.io) { PostPayloadStore.delete(payloadPath) }
                reportRest(sources.size)
            }

            if (willRetry) Result.retry() else Result.failure()
        } catch (e: Throwable) {
            android.util.Log.w("KemonosBulk", "prepare failed post=$postId", e)
            governor.reportFailure()
            /** Черновики поста больше не нужны: следующая попытка скачает заново. */
            withContext(dispatchers.io) { workDir.deleteRecursively() }

            /** Последняя попытка провалилась — пост всё равно выбывает из очереди. */
            val willRetry = runAttemptCount + 1 < MAX_ATTEMPTS
            if (!willRetry) {
                withContext(dispatchers.io) { PostPayloadStore.delete(payloadPath) }
                reportRest(sources.size)
            }

            if (willRetry) Result.retry() else Result.failure()
        }
    }

    /** Один файл поста отработан — полосе есть что показать. */
    private fun report(files: Int) {
        if (files <= 0) return

        reported.addAndGet(files)
        progress.advance(files)
    }

    /**
     * Дописывает полосе всё, за что пост ещё не отчитался.
     *
     * Без этого пост, брошенный до скачивания — уже в облаке, отменён, ни один
     * файл не дался, — навсегда оставался бы в знаменателе.
     */
    private fun reportRest(total: Int) = report(total - reported.get())

    /**
     * Записывает, чем кончился каждый архив поста.
     *
     * Нераспакованный архив уезжает в облако как есть, и пост при этом
     * считается выгруженным — следующий обход его пропустит. Эта запись даёт
     * такому посту второй шанс, когда подбор пароля станет умнее: по номеру
     * поколения видно, что его пробовали прежним разбором.
     */
    private suspend fun recordArchives(postId: String, outcomes: List<ArchiveOutcome>) {
        if (outcomes.isEmpty()) return

        val site = inputData.getString(KEY_SITE).orEmpty()
        val service = inputData.getString(KEY_SERVICE).orEmpty()
        val now = System.currentTimeMillis()

        runCatching {
            archives.record(
                outcomes.map { outcome ->
                    PostArchive(
                        postKey = "$site:$service:$postId",
                        archiveName = outcome.fileName,
                        creatorName = inputData.getString(KEY_CREATOR).orEmpty(),
                        postId = postId,
                        postTitle = inputData.getString(KEY_POST_TITLE).orEmpty(),
                        unpacked = outcome.unpacked,
                        candidates = outcome.candidates,
                        unpackRevision = UnpackRevision.CURRENT,
                        recordedAtMs = now,
                    )
                }
            )
        }
    }

    /**
     * Запоминает пост, из которого не удалось забрать ни одного файла.
     *
     * Очередь переносов о нём не знает — до неё он не дошёл, — и без этой
     * записи пропажа видна только тому, кто читает лог.
     */
    private suspend fun recordFailure(postId: String, reason: String, permanent: Boolean) {
        val service = inputData.getString(KEY_SERVICE).orEmpty()
        val site = inputData.getString(KEY_SITE).orEmpty()

        runCatching {
            failures.record(
                BulkFailure(
                    /** Зеркала нумеруют посты одинаково: без сайта ключи сошлись бы. */
                    id = "$site:$service:$postId",
                    service = service,
                    creatorName = inputData.getString(KEY_CREATOR).orEmpty(),
                    postId = postId,
                    postTitle = inputData.getString(KEY_POST_TITLE).orEmpty(),
                    reason = reason,
                    permanent = permanent,
                    failedAtMs = System.currentTimeMillis(),
                )
            )
        }
    }

    /**
     * Файлы поста качаются параллельно.
     *
     * Сколько их пойдёт реально, решает [PikPakConcurrencyGovernor]; последовательный
     * обход зажимал бы пост в один поток независимо от его решения.
     */
    private suspend fun downloadAll(
        sources: List<PostSourceFile>,
        workDir: File,
        failures: MutableList<Boolean>,
    ): List<DownloadedFile> = coroutineScope {
        sources.map { source -> async { downloadOrSkip(source, workDir, failures) } }.awaitAll()
    }.filterNotNull()

    /**
     * Отдельный файл может быть удалён с источника — у старых постов это обычное дело.
     *
     * Падать из-за него всем постом нельзя: один 404 иначе выбрасывает всё
     * остальное, что уже скачалось, и пост не сохраняется вообще.
     */
    private suspend fun downloadOrSkip(
        source: PostSourceFile,
        workDir: File,
        failures: MutableList<Boolean>,
    ): DownloadedFile? = try {
        downloadOne(source, workDir).also { report(1) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        android.util.Log.w("KemonosBulk", "file skipped: ${e.message}")

        val permanent = (e as? LocalDownloadException)?.isPermanent == true

        /** Список общий для параллельных загрузок поста. */
        synchronized(failures) { failures.add(permanent) }

        /** Пропавший файл для полосы такой же отработанный, как скачанный. */
        report(1)

        null
    }

    private suspend fun downloadOne(
        source: PostSourceFile,
        workDir: File,
    ): DownloadedFile? {
        val name = PikPakPaths.fileName(url = source.url, suggested = source.fileName)

        val local = governor.withSlot(TransferStage.DOWNLOAD) {
            val startedAt = System.currentTimeMillis()

            val file = downloader.download(
                url = source.url,
                fileName = name,
                subDir = PikPakCachePaths.downloadSubDir(workDir.name),
                /** Черновик поста всегда в кэше: в «Загрузки» уедут уже готовые имена. */
                keepInDownloads = false,
                onProgress = { _, _ -> },
            )

            governor.report(
                bytes = file.sizeBytes,
                millis = System.currentTimeMillis() - startedAt,
            )
            file
        }

        val path = local.uri.path ?: return null
        return DownloadedFile(file = File(path), fileName = name)
    }

    /**
     * Ставит подготовленные файлы во вторую стадию.
     *
     * Копия уже на устройстве, поэтому воркер переноса сразу перейдёт к отдаче
     * в облако — качать повторно нечего.
     */
    private suspend fun publishLocalCopies(
        files: List<su.afk.kemonos.pikpak.domain.useCase.PreparedFile>,
    ) {
        val downloadsPath = inputData.getString(KEY_DOWNLOADS_PATH).orEmpty()

        files.forEach { prepared ->
            val subDir = listOf(downloadsPath, prepared.subDir)
                .filter { it.isNotBlank() }
                .joinToString("/")

            /** Один незаписавшийся файл не повод терять весь пост. */
            runCatching {
                downloader.publishToDownloads(
                    source = prepared.source,
                    fileName = prepared.fileName,
                    subDir = subDir,
                )
            }
        }
    }

    private suspend fun enqueueTransfers(
        files: List<su.afk.kemonos.pikpak.domain.useCase.PreparedFile>,
        postId: String,
    ) {
        /** В режиме «tolko локально» второй стадии нет. */
        if (settingsStore.current().localOnly) return

        val basePath = inputData.getString(KEY_REMOTE_PATH).orEmpty()
        val now = System.currentTimeMillis()

        files.forEach { prepared ->
            val remotePath = listOf(basePath, prepared.subDir)
                .filter { it.isNotBlank() }
                .joinToString("/")

            val transfer = PikPakTransfer(
                id = PikPakPaths.transferId(
                    siteSlug = inputData.getString(KEY_SITE).orEmpty(),
                    service = inputData.getString(KEY_SERVICE).orEmpty(),
                    postId = postId,
                    url = "$remotePath/${prepared.fileName}",
                ),
                sourceUrl = prepared.source.toUri().toString(),
                fileName = prepared.fileName,
                remotePath = remotePath,
                site = inputData.getString(KEY_SITE),
                service = inputData.getString(KEY_SERVICE),
                creatorName = inputData.getString(KEY_CREATOR),
                postId = postId,
                postTitle = inputData.getString(KEY_POST_TITLE),
                status = PikPakTransferStatus.DOWNLOADED,
                localUri = prepared.source.toUri().toString(),
                sizeBytes = prepared.source.length(),
                progressBytes = prepared.source.length(),
                createdAtMs = now,
                updatedAtMs = now,
            )

            if (transfers.enqueue(transfer)) {
                scheduler.schedule(transfer.id)
            }
        }
    }

    companion object {
        const val KEY_POST_ID = "pikpak_post_id"

        /** Путь к файлу задания: ссылки и текст поста в Data не помещаются. */
        const val KEY_PAYLOAD = "pikpak_post_payload"
        const val KEY_SITE = "pikpak_post_site"
        const val KEY_SERVICE = "pikpak_post_service"
        const val KEY_CREATOR = "pikpak_post_creator"
        const val KEY_POST_TITLE = "pikpak_post_title"
        const val KEY_POST_PUBLISHED = "pikpak_post_published"
        const val KEY_POST_INDEX = "pikpak_post_index"
        const val KEY_REMOTE_PATH = "pikpak_post_remote_path"
        const val KEY_DOWNLOADS_PATH = "pikpak_post_downloads_path"

        const val PREPARE_DIR = "pikpak_prepare"
        private const val MAX_ATTEMPTS = 3
    }
}
