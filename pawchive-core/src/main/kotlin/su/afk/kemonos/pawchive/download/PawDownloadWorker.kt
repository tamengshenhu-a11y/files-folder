package su.afk.kemonos.pawchive.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.pawchive.archive.PostTexts
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.post.CommentDomain
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.archive.PawDownloadFinisher
import su.afk.kemonos.pawchive.posts.PawPostsRepository
import su.afk.kemonos.pawchive.drive.DriveCollectReport
import su.afk.kemonos.pawchive.drive.PawDriveDownloads
import su.afk.kemonos.storage.api.repository.comments.IStoreCommentsRepository
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository

/**
 * Обходит посты автора и отдаёт подходящие файлы системному загрузчику.
 *
 * Работой, а не корутиной экрана: уход с экрана замораживает процесс, и
 * постановка оборвалась бы на текущей странице. Сами байты качает
 * DownloadManager — он переживает смерть процесса и продолжает недокачанное.
 * Уже поставленные ссылки при повторе заново не ставятся, поэтому повторный
 * запуск не плодит копии. Те из них, что ещё качаются или не перенесены,
 * повтор дожидается и доводит до места, как свои: так очередь, оборванная
 * обновлением приложения, продолжается с того же места.
 */
@HiltWorker
class PawDownloadWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted params: WorkerParameters,
    private val posts: PawPostsRepository,
    private val downloadUtil: IDownloadUtil,
    private val domainResolver: IDomainResolver,
    private val tracked: ITrackedDownloadsRepository,
    private val handoff: PawPostHandoff,
    private val finisher: PawDownloadFinisher,
    private val comments: IStoreCommentsRepository,
    private val gate: PawDownloadGate,
    private val ledger: PawFileLedger,
    private val scheduler: PawDownloadScheduler,
    private val sweeper: PawSweeper,
    /** Ссылки Google Drive в постах. */
    private val drive: PawDriveDownloads,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val request = PawDownloadRequest.from(inputData) ?: return Result.failure()
        val name = request.uniqueName()
        scheduler.markRunning(id, name)
        try {
            val result = walk(request)
            /**
             * Кончилась насовсем — удачно или нет. Ошибки считаются в пределах
             * одной очереди, поэтому счёт с нуля. Остановленную системой
             * WorkManager поднимет сам, что бы она ни вернула.
             */
            if (result !is Result.Retry && !isStopped) {
                gate.clearFailures(name)
                scheduler.ended(name)
            }
            return result
        } finally {
            scheduler.markNotRunning(id, name)
        }
    }

    private suspend fun walk(request: PawDownloadRequest): Result {
        if (!gate.isCurrent(request.runToken)) return Result.success()
        val notificationId = PawDownloadNotifications.idFor(request.uniqueName())
        val title = appContext.getString(R.string.paw_download_notif_title, request.creatorName)

        show(notificationId, title, appContext.getString(R.string.paw_download_notif_scanning))

        return try {
            /** Очередь-повтор ссылок Drive после решения человека: постов в ней нет. */
            val retry = request.drivePath?.let(drive::readRetry)
            if (request.drivePath != null && retry == null) {
                finish(notificationId, title, appContext.getString(R.string.paw_download_notif_missing))
                return Result.success()
            }
            val snapshot = request.snapshotPath?.let(handoff::read)
            val batch = request.batchPath?.let(handoff::readMany)
            /**
             * Выбранные посты нумеруются как одиночные: их место в ленте
             * автора без обхода всей ленты не известно.
             */
            val singlePost = request.postId != null || request.batchPath != null
            val found = when {
                retry != null -> emptyList()
                batch != null -> batch
                snapshot != null -> listOf(snapshot)
                request.postId != null -> listOfNotNull(posts.findPost(request.service, request.creatorId, request.postId))
                else -> posts.allPosts(request.service, request.creatorId)
            }

            if (isStopped) return Result.success()

            if (retry == null && singlePost && found.isEmpty()) {
                finish(notificationId, title, appContext.getString(R.string.paw_download_notif_missing))
                return Result.success()
            }

            val planned = planDownloads(
                postsNewestFirst = found,
                selected = request.kinds,
                urlOf = urlOf(request.service),
                numberFromOldest = !singlePost,
            )

            /** Ссылки Drive в постах: качает их только загрузчик приложения ([PawDriveDownloads.supported]). */
            val wantsDrive = drive.supported && (retry != null || PawFileKind.DRIVE in request.kinds)

            if (planned.isEmpty() && !wantsDrive) {
                finish(notificationId, title, appContext.getString(R.string.paw_download_notif_none))
                return Result.success()
            }

            /**
             * Файлы, которые эта же очередь отдала загрузчику до того, как её
             * оборвали: обновлением приложения или смертью процесса. Загрузчик
             * их докачивает (или уже докачал), а ждать, переносить и
             * распаковывать их, кроме этого запуска, некому.
             */
            val carried = HashMap(finisher.unfinishedFor(planned.map { it.url }))

            /**
             * Свои загрузки приложения, которые качались, когда процесс умер, сами
             * не продолжатся (системные продолжает системный загрузчик): с того
             * же байта, по одной в очередь к серверу.
             */
            downloadUtil.resumeInterrupted(carried.values)
                .takeIf { it > 0 }
                ?.let { android.util.Log.i("PawchiveDownload", "resumed $it interrupted downloads") }

            /**
             * Загрузки, закончившиеся без воркера (перезапуск из списка),
             * отмечаются и переносятся на место. Свои файлы очередь переносит
             * сама, с текстами постов для паролей. Если идёт другая очередь,
             * её архивы остаются ей, а картинки и видео пароля не ждут.
             */
            finisher.sweepFinished(
                skip = carried.values.toSet(),
                archivesToo = scheduler.unfinishedScans(except = id) == 0,
            )

            /**
             * Текст поста для пароля архива — только для постов с архивами, один
             * раз на пост: за ним ходят в комментарии, а картинкам он не нужен.
             * Посты с архивами из Drive добавляются, когда их ссылки разобраны.
             */
            val archivePosts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
            planned.filter { it.kind.isArchive() }.mapTo(archivePosts) { it.postId }
            val textCache = java.util.concurrent.ConcurrentHashMap<String, String>()
            val textsFor: PostTexts = { postId ->
                if (postId !in archivePosts) {
                    null
                } else {
                    textCache[postId] ?: run {
                        val post = found.firstOrNull { it.id == postId }
                        /** У очереди-повтора постов нет: текст — с сервера. */
                        if (post != null) passwordText(post) else remotePasswordText(request.service, request.creatorId, postId)
                    }?.also { textCache[postId] = it }
                }
            }

            val already = tracked.observeAll().first()
                .map { it.url.substringBefore('?') }
                .toMutableSet()
            already += gate.skipped()

            var queued = 0
            var alreadyHave = 0
            val queuedIds = mutableListOf<Long>()
            val carriedIds = mutableListOf<Long>()
            val queuedPosts = mutableSetOf<String>()
            /** Всё, что эта очередь отдала загрузчику: по нему ходит [placer]. */
            val handedOver = java.util.Collections.synchronizedList(mutableListOf<Long>())
            val handingDone = CompletableDeferred<Unit>()
            var driveReport = DriveCollectReport()
            coroutineScope {
            /**
             * Пока очередь отдаёт файлы — у большого автора это часы, —
             * докачанные уходят на место каждые несколько секунд, а не все разом
             * в конце: иначе их не видно ни здесь, ни в файловом менеджере.
             * Останавливается сам, по сигналу, а не отменой: посреди
             * распаковки отменять нельзя.
             */
            val placer = launch {
                var ticks = 0
                while (withTimeoutOrNull(PLACE_EVERY_MS) { handingDone.await() } == null) {
                    val ids = synchronized(handedOver) { handedOver.toList() }
                    runCatching { finisher.placeReady(ids, textsFor) }
                        .onFailure { android.util.Log.w("PawchiveDownload", "placing finished files failed", it) }
                    /**
                     * И чужие готовые — перезапущенные из списка и прочие: пока
                     * очередь идёт, обход по каждому докачанному не ставится
                     * ([PawDownloadCompletion]). Архивы ждут конца: им нужен текст поста.
                     */
                    if (++ticks % SWEEP_EVERY_TICKS == 0) {
                        runCatching { finisher.sweepFinished(skip = ids.toSet(), archivesToo = false) }
                            .onFailure { android.util.Log.w("PawchiveDownload", "sweeping other finished files failed", it) }
                    }
                }
            }

            /** Отдаёт файлы загрузчику по одному, с местом и очередью к серверу. @return false — очередь остановили. */
            suspend fun handOver(files: List<PlannedDownload>): Boolean {
                for (file in files) {
                    if (isStopped || !gate.isCurrent(request.runToken)) return false
                    /** Отдан загрузчику прошлым запуском: ждём его ниже вместе со своими, заново не ставим. */
                    val earlier = carried[file.url.substringBefore('?')]
                    if (earlier != null) {
                        carriedIds += earlier
                        handedOver += earlier
                        queuedPosts += file.postId
                        continue
                    }
                    /** Уже скачан когда-то: под другим именем, распакован, убран из списка — всё равно не качаем. */
                    if (ledger.contains(file.url)) {
                        alreadyHave++
                        continue
                    }
                    if (!shouldEnqueueDownload(runIsCurrent = true, url = file.url, blockedUrls = already)) continue
                    already += file.url.substringBefore('?')

                    val onDisk = downloadUtil.isAlreadyOnDisk(
                        url = file.url,
                        fileName = file.sourceName,
                        service = request.service,
                        creatorName = request.creatorName,
                        postId = file.postId,
                        postTitle = file.postTitle,
                        postIndex = file.postIndex,
                        postPublished = file.postPublished,
                        fileIndex = file.fileIndex,
                        overrideName = file.overrideName,
                    )
                    if (onDisk) {
                        ledger.record(file.url)
                        alreadyHave++
                        continue
                    }
                    /** Тот же файл прямо сейчас ставит другой воркер (автор целиком и отдельный пост сразу). */
                    if (!ledger.claim(file.url)) {
                        alreadyHave++
                        continue
                    }

                    downloadUtil.awaitQueueSlot()
                    if (isStopped || !gate.isCurrent(request.runToken)) return false

                    queuedPosts += file.postId
                    /** Сам приложением, внутри этого воркера: системный загрузчик в фоне держит квота заданий. */
                    val downloadId = downloadUtil.enqueueQueueDownload(
                        url = file.url,
                        fileName = file.sourceName,
                        service = request.service,
                        creatorName = request.creatorName,
                        postId = file.postId,
                        postTitle = file.postTitle,
                        postIndex = file.postIndex,
                        postPublished = file.postPublished,
                        fileIndex = file.fileIndex,
                        overrideName = file.overrideName,
                    )
                    queuedIds += downloadId
                    handedOver += downloadId
                    queued++
                    show(
                        notificationId,
                        title,
                        appContext.getString(R.string.paw_download_notif_progress, queued + carriedIds.size),
                    )
                }
                return true
            }

            val stillGoing = handOver(planned)

            /**
             * Ссылки Google Drive — после файлов источника: те уже качаются,
             * пока здесь листаются папки Drive. Файлы ложатся в папку своего поста.
             */
            if (stillGoing && wantsDrive && !isStopped && gate.isCurrent(request.runToken)) {
                show(notificationId, title, appContext.getString(R.string.paw_download_notif_drive))
                val stillCurrent = { !isStopped && gate.isCurrent(request.runToken) }
                driveReport = if (retry != null) {
                    drive.collectRetry(retry, stillCurrent)
                } else {
                    val ordered = if (singlePost) found else found.asReversed()
                    val indexById = ordered.withIndex().associate { (index, post) -> post.id to index + 1 }
                    drive.collect(
                        service = request.service,
                        creatorId = request.creatorId,
                        creatorName = request.creatorName,
                        postsInOrder = ordered,
                        postIndexOf = { post -> if (singlePost) null else indexById[post.id] },
                        stillCurrent = stillCurrent,
                    )
                }
                val driveFiles = driveReport.files.map { file ->
                    val name = file.path.substringAfterLast('/')
                    PlannedDownload(
                        url = file.url,
                        sourceName = name,
                        kind = PawFileKind.classify(name, name) ?: PawFileKind.DRIVE,
                        postId = file.postId,
                        postTitle = file.postTitle,
                        postPublished = file.postPublished,
                        postIndex = file.postIndex,
                        fileIndex = 0,
                        overrideName = file.path,
                    )
                }
                driveFiles.filter { it.kind.isArchive() }.mapTo(archivePosts) { it.postId }
                val carriedDrive = finisher.unfinishedFor(driveFiles.map { it.url })
                carried += carriedDrive
                downloadUtil.resumeInterrupted(carriedDrive.values)
                android.util.Log.i(
                    "PawchiveDownload",
                    "drive: links=${driveReport.links} files=${driveFiles.size} waiting=${driveReport.waiting} " +
                        "gone=${driveReport.gone} skipped=${driveReport.skipped} failed=${driveReport.failed}",
                )
                handOver(driveFiles)
            }
            handingDone.complete(Unit)
            placer.join()
            }

            /** Распаковка постов этой очереди, которую оборвало обновление или падение. */
            val postIds = found.mapTo(HashSet()) { it.id } + queuedPosts
            val interrupted = finisher.interruptedPosts().filterTo(HashSet()) { it in postIds }
            val waitFor = carriedIds + queuedIds

            val passwordNeeded = if ((waitFor.isEmpty() && interrupted.isEmpty()) || !gate.isCurrent(request.runToken)) {
                0
            } else {
                show(notificationId, title, appContext.getString(R.string.paw_download_notif_extracting))
                val interruptedTexts = found.filter { it.id in interrupted && it.id in archivePosts }
                    .associate { post -> post.id to passwordText(post) }
                finisher.resumeInterrupted(interruptedTexts, onlyPosts = postIds)
                finisher.settleWith(
                    downloadIds = waitFor,
                    textsFor = textsFor,
                    stillCurrent = { gate.isCurrent(request.runToken) && !isStopped },
                )
            }

            /**
             * Этот запуск остановила система (время вышло, пропала сеть):
             * WorkManager поднимет очередь снова, и та продолжит с того же
             * места. Итог показывать рано.
             */
            if (isStopped) return Result.retry()

            /** Докачанное без очереди, пока она ждала своё. Идут другие — обход дождётся последней. */
            sweeper.request()

            val total = queued + carriedIds.size
            val done = when {
                passwordNeeded > 0 -> appContext.getString(R.string.paw_download_notif_password, total)
                alreadyHave > 0 -> appContext.getString(R.string.paw_download_notif_done_skipped, total, alreadyHave)
                total == 0 && driveReport.waiting == 0 -> appContext.getString(R.string.paw_download_notif_none)
                else -> appContext.getString(R.string.paw_download_notif_done, total)
            }
            val driveNote = driveReport.limited.takeIf { it > 0 }
                ?.let { appContext.getString(R.string.paw_download_notif_drive_limited, it) }
            finish(notificationId, title, listOfNotNull(done, driveNote).joinToString("\n"))
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("PawchiveDownload", "download walk failed", error)
            if (isStopped || !gate.isCurrent(request.runToken)) Result.success()
            else if (gate.retryAfterFailure(request.uniqueName())) Result.retry()
            else Result.failure()
        }
    }

    /** Текст поста для пароля архива: заголовок, текст и комментарии. */
    private suspend fun passwordText(post: su.afk.kemonos.domain.models.PostDomain): String {
        val cached = comments.getCommentsOrNull(post.service, post.userId, post.id)
        val commentText = if (cached != null) {
            cached.joinToString("\n") { commentTextOf(it) }
        } else {
            this.posts.archivePasswordText(post.service, post.userId, post.id).orEmpty()
        }
        return listOfNotNull(post.title, post.content, post.substring, commentText).joinToString("\n")
    }

    /** То же для поста, которого нет в очереди (повтор ссылок Drive): всё с сервера. */
    private suspend fun remotePasswordText(service: String, creatorId: String, postId: String): String? {
        val content = posts.postContent(service, creatorId, postId)
        val commentText = posts.archivePasswordText(service, creatorId, postId)
        return listOfNotNull(content, commentText).joinToString("\n").ifBlank { null }
    }

    private fun commentTextOf(comment: CommentDomain): String =
        (listOf(comment.content) + comment.revisions.map { it.content })
            .filter { it.isNotBlank() }
            .joinToString("\n")

    private fun urlOf(service: String): (AttachmentDomain) -> String {
        val fileHost = domainResolver.fileBaseUrlByService(service)
        val scheme = domainResolver.mediaUrlSchemeByService(service)
        return { attachment -> attachment.pawchiveFileUrl(fileHost, scheme) }
    }

    private suspend fun show(notificationId: Int, title: String, text: String) {
        runCatching {
            setForeground(PawDownloadNotifications.foregroundInfo(appContext, title, text, notificationId))
        }
    }

    private fun finish(notificationId: Int, title: String, text: String) {
        runCatching {
            /**
             * Другой id: система снимает уведомление переднего плана вместе с
             * сервисом, и итог на том же id пропал бы сразу.
             */
            PawDownloadNotifications.showFinished(appContext, title, text, notificationId + FINISHED_OFFSET)
        }
    }

    private companion object {
        const val FINISHED_OFFSET = 8_000

        /** Как часто докачанное уходит на место, пока очередь ещё отдаёт файлы. */
        const val PLACE_EVERY_MS = 3_000L

        /** Чужие готовые файлы — раз в минуту ([PLACE_EVERY_MS] × это). */
        const val SWEEP_EVERY_TICKS = 20
    }
}
