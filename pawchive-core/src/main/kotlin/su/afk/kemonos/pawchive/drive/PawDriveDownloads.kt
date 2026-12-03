package su.afk.kemonos.pawchive.drive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.pawchive.posts.PawPostsRepository
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.net.SourceRequestPacer
import java.io.File
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/** Файл Drive, который очередь отдаст загрузчику, — с постом, к которому он относится. */
data class DrivePlannedFile(
    /** `gdrive://…`. */
    val url: String,
    /** Путь внутри папки поста ([su.afk.kemonos.download.api.IDownloadUtil.enqueueQueueDownload]). */
    val path: String,
    val postId: String,
    val postTitle: String?,
    val postPublished: String?,
    val postIndex: Int?,
)

/** Итог обхода ссылок Drive одной очереди. */
data class DriveCollectReport(
    val files: List<DrivePlannedFile> = emptyList(),
    /** Сколько ссылок нашлось. */
    val links: Int = 0,
    /** Сколько новых ссылок ждёт решения про учётную запись. */
    val waiting: Int = 0,
    /** Удалены (404). */
    val gone: Int = 0,
    /** Требуют входа, а для автора решено их не качать. */
    val skipped: Int = 0,
    val failed: Int = 0,
    /** Файлы, которые Google сейчас не отдаёт: лимит скачиваний (до суток). */
    val limited: Int = 0,
)

/** Что передаётся очереди, повторяющей ссылки после решения человека. */
@Serializable
data class DriveRetry(
    /** Учётная запись, выбранная человеком; null — как решено в настройках. */
    val account: String? = null,
    val links: List<PendingDriveLink>,
)

/**
 * Ссылки Google Drive в постах очереди → файлы для загрузчика.
 *
 * Текст поста целиком есть только у самого поста (в ленте — первые полсотни
 * знаков), поэтому для многих постов сперва ищется, в каких из них вообще
 * есть `google.com`: поиск по автору — несколько запросов, а не по одному на пост.
 *
 * Каждая ссылка сперва пробуется без входа. Закрытая — по решению для её
 * автора ([decide]): через учётную запись, пропустить или спросить. Спросить
 * из фона нельзя, поэтому такие ссылки ложатся в [DrivePendingStore], а
 * приложение показывает уведомление.
 */
@Singleton
class PawDriveDownloads @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val posts: PawPostsRepository,
    private val clients: DriveClients,
    private val accounts: DriveAccountStore,
    private val pending: DrivePendingStore,
    private val tokens: Optional<DriveTokenSource>,
    private val downloadUtil: IDownloadUtil,
    private val uiSettings: IUiSettingsReader,
    private val index: DriveFileIndex,
    /** Ссылки и файлы, которых у Google больше нет: их не открываем. */
    private val unavailable: su.afk.kemonos.pawchive.download.PawUnavailableFiles,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Может ли эта сборка качать файлы Drive: их качает только загрузчик самого приложения. */
    val supported: Boolean get() = downloadUtil.canFetchInApp(PROBE_URL)

    /** Есть ли куда просить токен учётной записи (в этой сборке есть вход Google). */
    val accountsAvailable: Boolean get() = tokens.isPresent

    /**
     * @param postsInOrder посты в порядке нумерации очереди.
     * @param postIndexOf номер поста в имени файла (null — пост качают отдельно).
     * @param stillCurrent false — очередь остановили: дальше не обходить.
     */
    suspend fun collect(
        service: String,
        creatorId: String,
        creatorName: String,
        postsInOrder: List<PostDomain>,
        postIndexOf: (PostDomain) -> Int?,
        stillCurrent: () -> Boolean,
    ): DriveCollectReport {
        if (!supported || postsInOrder.isEmpty()) return DriveCollectReport()
        val texts = textsOf(service, creatorId, postsInOrder, stillCurrent)
        val run = Run(creatorName = creatorName, prefixed = !hasPostFolder(), goneKeys = unavailable.keys())
        for (post in postsInOrder) {
            if (!stillCurrent()) break
            val text = texts[post.id] ?: continue
            val context = PostContext(
                service = service,
                creatorId = creatorId,
                creatorName = creatorName,
                postId = post.id,
                postTitle = post.title,
                postPublished = post.published ?: post.added,
                postIndex = postIndexOf(post),
            )
            DriveLinks.find(text).forEach { ref ->
                if (!stillCurrent()) return@forEach
                run.links++
                run.resolve(ref, context)
            }
        }
        return run.finish()
    }

    /**
     * Ссылки, по которым человек решил ([DriveRetry]): с выбранной учётной
     * записью или по правилам. Удачные уходят из ожидающих, остальные
     * остаются с новой причиной.
     */
    suspend fun collectRetry(retry: DriveRetry, stillCurrent: () -> Boolean): DriveCollectReport {
        if (!supported || retry.links.isEmpty()) return DriveCollectReport()
        val run = Run(creatorName = retry.links.first().creatorName, prefixed = !hasPostFolder(), goneKeys = unavailable.keys())
        for (link in retry.links) {
            if (!stillCurrent()) break
            val ref = DriveRefText.decode(link.ref) ?: continue
            val context = PostContext(
                service = link.service,
                creatorId = link.creatorId,
                creatorName = link.creatorName,
                postId = link.postId,
                postTitle = link.postTitle,
                postPublished = link.postPublished,
                postIndex = link.postIndex,
            )
            run.links++
            val outcome = if (retry.account != null) run.resolveWith(ref, context, listOf(retry.account), remember = false)
            else run.resolve(ref, context)
            /**
             * Решённая ссылка из ожидающих уходит. Снова ждущая заменяет там
             * себя записью с новой причиной ([Run.finish]), а неудачная остаётся как была.
             */
            if (outcome != Outcome.WAITING && outcome != Outcome.FAILED) pending.remove(listOf(link.key))
        }
        return run.finish()
    }

    /** Записать решение для очереди-повтора; путь уходит в [su.afk.kemonos.pawchive.download.PawDownloadRequest]. */
    fun saveRetry(retry: DriveRetry): String {
        val dir = File(appContext.filesDir, RETRY_DIR).apply { mkdirs() }
        val file = File(dir, "retry-${System.currentTimeMillis()}-${retry.links.hashCode().toUInt().toString(16)}.json")
        file.writeText(json.encodeToString(DriveRetry.serializer(), retry))
        return file.path
    }

    fun readRetry(path: String): DriveRetry? =
        runCatching { json.decodeFromString(DriveRetry.serializer(), File(path).readText()) }.getOrNull()

    /** Текст постов, где есть ссылки Google; у постов из ленты — с сервера. */
    private suspend fun textsOf(
        service: String,
        creatorId: String,
        postsInOrder: List<PostDomain>,
        stillCurrent: () -> Boolean,
    ): Map<String, String> {
        val texts = HashMap<String, String>()
        val without = mutableListOf<PostDomain>()
        postsInOrder.forEach { post ->
            val full = post.content
            if (full != null) texts[post.id] = listOfNotNull(post.title, full).joinToString("\n") else without += post
        }
        if (without.isEmpty()) return texts
        val candidates: Collection<PostDomain> = if (without.size <= DIRECT_FETCH) {
            without
        } else {
            val found = posts.postIdsContaining(service, creatorId, SEARCH_TEXT)
            when {
                found != null -> without.filter { it.id in found }
                without.size <= FALLBACK_FETCH -> without
                else -> {
                    android.util.Log.w(TAG, "search failed; Drive links of ${without.size} posts not looked at")
                    emptyList()
                }
            }
        }
        for (post in candidates) {
            if (!stillCurrent()) break
            SourceRequestPacer.awaitTurn()
            val content = posts.postContent(service, creatorId, post.id) ?: continue
            texts[post.id] = listOfNotNull(post.title, content).joinToString("\n")
        }
        return texts
    }

    /** Раскладка с папкой поста: файлы Drive ложатся в неё. Без неё — в папку с началом имени поста. */
    private suspend fun hasPostFolder(): Boolean =
        when (uiSettings.prefs.first().downloadFolderMode) {
            DownloadFolderMode.CREATOR_POST_ID,
            DownloadFolderMode.CREATOR_POST_TITLE_ID,
            DownloadFolderMode.POST_ID,
            DownloadFolderMode.POST_TITLE_ID -> true
            DownloadFolderMode.CREATOR,
            DownloadFolderMode.SITE_CREATOR -> false
        }

    private data class PostContext(
        val service: String,
        val creatorId: String,
        val creatorName: String,
        val postId: String,
        val postTitle: String?,
        val postPublished: String?,
        val postIndex: Int?,
    ) {
        val creatorKey: String get() = creatorKey(service, creatorId)
    }

    private enum class Outcome { TAKEN, WAITING, GONE, SKIPPED, FAILED }

    /**
     * Обход одной очереди: одна и та же папка из многих постов листается один раз.
     *
     * @param goneKeys ключи [su.afk.kemonos.pawchive.download.FileIdentity] того, чего у источника нет.
     */
    private inner class Run(val creatorName: String, val prefixed: Boolean, val goneKeys: Set<String>) {
        val expander = DriveExpander(clients.web, clients.api, tokens.orElse(null))
        val cache = HashMap<Pair<String, String?>, DriveExpansion>()
        val files = mutableListOf<DrivePlannedFile>()
        val waiting = mutableListOf<PendingDriveLink>()
        var links = 0
        var gone = 0
        var skipped = 0
        var failed = 0
        var limited = 0
        val keysByPost = HashMap<String, MutableSet<String>>()

        /** Ссылки, которые этот обход нашёл удалёнными: записываются в конце. */
        val newlyGone = LinkedHashSet<String>()

        suspend fun expand(ref: DriveRef, account: String?): DriveExpansion {
            val key = DriveLinks.keyOf(ref) to account
            cache[key]?.let { return it }
            var result = expander.expand(ref, account)
            /** Google попросил подождать: одна пауза и вторая попытка. */
            if (result is DriveExpansion.Busy) {
                delay(BUSY_WAIT_MS)
                result = expander.expand(ref, account)
            }
            cache[key] = result
            return result
        }

        suspend fun resolve(ref: DriveRef, context: PostContext): Outcome {
            /** Удалена, как выяснил прошлый обход: Google про неё больше не спрашиваем. */
            val linkUrl = goneLinkUrl(ref)
            if (su.afk.kemonos.pawchive.download.FileIdentity.keyOf(linkUrl) in goneKeys) return Outcome.GONE.also { gone++ }
            return when (val open = expand(ref, null)) {
                is DriveExpansion.Files -> add(open, context)
                DriveExpansion.NeedsAccount -> when (val decision = decide(accounts.current(), context.creatorKey)) {
                    DriveDecision.Skip -> Outcome.SKIPPED.also { skipped++ }
                    DriveDecision.Ask -> wait(ref, context, PendingReason.NEEDS_ACCOUNT, null)
                    is DriveDecision.Use -> resolveWith(ref, context, decision.accounts, decision.remember)
                }
                /** Без входа Google ответил 404: удалена. Закрытая отвечает иначе (вход, 401, 403). */
                DriveExpansion.Gone -> {
                    newlyGone += linkUrl
                    Outcome.GONE.also { gone++ }
                }
                else -> {
                    android.util.Log.i(TAG, "drive link not taken: $open")
                    Outcome.FAILED.also { failed++ }
                }
            }
        }

        /** Учётные записи по очереди: первая, у которой есть доступ. */
        suspend fun resolveWith(ref: DriveRef, context: PostContext, order: List<String>, remember: Boolean): Outcome {
            var reason = PendingReason.NO_ACCESS
            var tried: String? = null
            for (account in order) {
                when (val result = expand(ref, account)) {
                    is DriveExpansion.Files -> {
                        if (remember) accounts.setRule(context.creatorKey, DriveCreatorRule(account, context.creatorName))
                        return add(result, context)
                    }
                    DriveExpansion.NoAccess, DriveExpansion.Gone, DriveExpansion.NeedsAccount -> {
                        if (tried == null) tried = account
                    }
                    DriveExpansion.NeedsConfirm -> {
                        reason = PendingReason.CONFIRM
                        tried = account
                    }
                    is DriveExpansion.Unavailable -> return wait(ref, context, PendingReason.UNAVAILABLE, account)
                    else -> {
                        android.util.Log.i(TAG, "drive link via account not taken: $result")
                        failed++
                        return Outcome.FAILED
                    }
                }
            }
            return wait(ref, context, reason, tried)
        }

        private fun add(expansion: DriveExpansion.Files, context: PostContext): Outcome {
            if (expansion.truncated) android.util.Log.w(TAG, "a Drive folder was cut at ${DriveExpander.MAX_FILES} files")
            val folder = if (prefixed) {
                DownloadFileName.prefix(context.postIndex, context.postPublished, context.postTitle) + PREFIXED_FOLDER + "/"
            } else {
                ""
            }
            limited += expansion.limited
            val keys = keysByPost.getOrPut(DriveFileIndex.postKey(context.service, context.creatorId, context.postId)) { HashSet() }
            expansion.jobs.forEach { job ->
                su.afk.kemonos.pawchive.download.FileIdentity.keyOf(job.uri.encode())?.let(keys::add)
                files += DrivePlannedFile(
                    url = job.uri.encode(),
                    path = folder + job.path,
                    postId = context.postId,
                    postTitle = context.postTitle,
                    postPublished = context.postPublished,
                    postIndex = context.postIndex,
                )
            }
            return Outcome.TAKEN
        }

        private fun wait(ref: DriveRef, context: PostContext, reason: PendingReason, account: String?): Outcome {
            waiting += PendingDriveLink(
                service = context.service,
                creatorId = context.creatorId,
                creatorName = context.creatorName,
                postId = context.postId,
                postTitle = context.postTitle,
                postPublished = context.postPublished,
                postIndex = context.postIndex,
                ref = DriveRefText.encode(ref),
                reason = reason,
                account = account,
                addedAtMs = System.currentTimeMillis(),
            )
            return Outcome.WAITING
        }

        suspend fun finish(): DriveCollectReport {
            newlyGone.forEach { unavailable.markGone(it) }
            val added = pending.add(waiting)
            index.record(keysByPost)
            if (waiting.isNotEmpty()) DriveNotice.showWaiting(appContext, pending.all().size)
            /** Один и тот же файл из разных ссылок — один раз, в первом посте. */
            val unique = files.distinctBy { it.url.substringBefore('?') }
            return DriveCollectReport(
                files = unique,
                links = links,
                waiting = added,
                gone = gone,
                skipped = skipped,
                failed = failed,
                limited = limited,
            )
        }
    }

    companion object {
        /**
         * Запись об удалённой ссылке: не файл для загрузчика, а сама ссылка
         * (папка тоже), — `gdrive://link/folder:<id>`.
         */
        internal fun goneLinkUrl(ref: DriveRef): String = DriveUri.SCHEME + "link/" + DriveLinks.keyOf(ref)

        private const val TAG = "PawchiveDrive"
        private const val PROBE_URL = "gdrive://file/probe"
        private const val SEARCH_TEXT = "google.com"
        private const val RETRY_DIR = "drive-retry"

        /** Столько постов без текста открываем по одному, без поиска. */
        private const val DIRECT_FETCH = 3

        /** Поиск не удался: столько постов ещё можно открыть по одному. */
        private const val FALLBACK_FETCH = 60

        private const val BUSY_WAIT_MS = 30_000L

        /** Папка для файлов Drive, когда у поста своей папки нет. */
        const val PREFIXED_FOLDER = "Google Drive"
    }
}
