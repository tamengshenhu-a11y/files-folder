package su.afk.kemonos.pawchive.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.post.CommentDomain
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.archive.PawDownloadFinisher
import su.afk.kemonos.pawchive.posts.PawPostsRepository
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
 * Уже поставленные ссылки при повторе пропускаются, поэтому повторный запуск
 * не плодит копии.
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
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val request = PawDownloadRequest.from(inputData) ?: return Result.failure()
        if (!gate.isCurrent(request.runToken)) return Result.success()
        val notificationId = PawDownloadNotifications.idFor(request.uniqueName())
        val title = appContext.getString(R.string.paw_download_notif_title, request.creatorName)

        show(notificationId, title, appContext.getString(R.string.paw_download_notif_scanning))

        return try {
            val snapshot = request.snapshotPath?.let(handoff::read)
            val singlePost = request.postId != null
            val found = when {
                snapshot != null -> listOf(snapshot)
                singlePost -> listOfNotNull(posts.findPost(request.service, request.creatorId, request.postId))
                else -> posts.allPosts(request.service, request.creatorId)
            }

            if (isStopped) return Result.success()

            if (singlePost && found.isEmpty()) {
                finish(notificationId, title, appContext.getString(R.string.paw_download_notif_missing))
                return Result.success()
            }

            val planned = planDownloads(
                postsNewestFirst = found,
                selected = request.kinds,
                urlOf = urlOf(request.service),
                numberFromOldest = !singlePost,
            )

            if (planned.isEmpty()) {
                finish(notificationId, title, appContext.getString(R.string.paw_download_notif_none))
                return Result.success()
            }

            val already = tracked.observeAll().first()
                .map { it.url.substringBefore('?') }
                .toMutableSet()
            already += gate.skipped()

            var queued = 0
            val queuedIds = mutableListOf<Long>()
            val queuedPosts = mutableSetOf<String>()
            for (file in planned) {
                if (isStopped || !gate.isCurrent(request.runToken)) break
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
                )
                if (onDisk) continue

                downloadUtil.awaitDownloadSlot()
                if (isStopped || !gate.isCurrent(request.runToken)) break

                queuedPosts += file.postId
                queuedIds += downloadUtil.enqueueSystemDownload(
                    url = file.url,
                    fileName = file.sourceName,
                    service = request.service,
                    creatorName = request.creatorName,
                    postId = file.postId,
                    postTitle = file.postTitle,
                    postIndex = file.postIndex,
                    postPublished = file.postPublished,
                    fileIndex = file.fileIndex,
                )
                queued++
                show(
                    notificationId,
                    title,
                    appContext.getString(R.string.paw_download_notif_progress, queued),
                )
            }

            val passwordNeeded = if (queuedIds.isEmpty() || !gate.isCurrent(request.runToken)) {
                0
            } else {
                show(notificationId, title, appContext.getString(R.string.paw_download_notif_extracting))
                finisher.settle(
                    downloadIds = queuedIds,
                    textsByPost = passwordTexts(found.filter { it.id in queuedPosts }, planned),
                    stillCurrent = { gate.isCurrent(request.runToken) && !isStopped },
                )
            }

            val done = if (passwordNeeded > 0) {
                appContext.getString(R.string.paw_download_notif_password, queued)
            } else {
                appContext.getString(R.string.paw_download_notif_done, queued)
            }
            finish(notificationId, title, done)
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("PawchiveDownload", "download walk failed", error)
            if (isStopped || !gate.isCurrent(request.runToken)) Result.success()
            else if (runAttemptCount < MAX_ATTEMPTS) Result.retry()
            else Result.failure()
        }
    }

    private suspend fun passwordTexts(
        posts: List<su.afk.kemonos.domain.models.PostDomain>,
        planned: List<PlannedDownload>,
    ): Map<String, String> {
        val archivePosts = planned
            .filter { it.kind == PawFileKind.ZIP || it.kind == PawFileKind.RAR || it.kind == PawFileKind.SEVEN_Z }
            .map { it.postId }
            .toSet()
        if (archivePosts.isEmpty()) return emptyMap()

        return posts.filter { it.id in archivePosts }.associate { post ->
            val cached = comments.getCommentsOrNull(post.service, post.userId, post.id)
            val commentText = if (cached != null) {
                cached.joinToString("\n") { commentTextOf(it) }
            } else {
                this.posts.archivePasswordText(post.service, post.userId, post.id).orEmpty()
            }
            post.id to listOfNotNull(post.title, post.content, post.substring, commentText).joinToString("\n")
        }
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
        const val MAX_ATTEMPTS = 3
        const val FINISHED_OFFSET = 8_000
    }
}
