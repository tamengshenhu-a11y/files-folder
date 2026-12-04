package su.afk.kemonos.download.util

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import java.io.File
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import su.afk.kemonos.domain.slug
import su.afk.kemonos.download.api.IDownloadStaging
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.selectedSiteByService
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import su.afk.kemonos.download.domain.usecase.DownloadFeeder
import su.afk.kemonos.download.domain.usecase.WAITING_LABEL
import su.afk.kemonos.download.inapp.InAppDownloader
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.net.SourcePolitePolicy
import su.afk.kemonos.utils.net.SourceRequestPacer
import javax.inject.Inject
import javax.inject.Singleton

private const val APP_DOWNLOAD_DIR = "Kemonos"
private const val MAX_CREATOR_LEN = 50
private const val MAX_SERVICE_LEN = 40
private const val SLOT_POLL_MS = 400L

/**
 * Whether the system downloader may write at [target]: not inside the app's
 * internal storage ([appDataDir], /data/data/<package> or /data/user/N/<package>)
 * nor anywhere else under /data.
 */
internal fun systemDownloaderCanWrite(target: String, appDataDir: String): Boolean {
    val path = target.replace('\\', '/')
    val data = appDataDir.replace('\\', '/').trimEnd('/')
    return !(path == data || path.startsWith("$data/")) && !path.startsWith("/data/")
}

/** At most this many turns at the source wait for the in-app downloads of callers that took them. */
private const val MAX_TURNS_GIVEN = 2

/** Сколько заданий держим у загрузчика сверх качающихся. */
private const val MAX_OUTSTANDING = 25

/** Servers whose pauses are kept apart ([DownloadUtil.awaitQueueSlot]). */
private const val SERVER_SOURCE = su.afk.kemonos.download.inapp.InAppDownloader.SERVER_SOURCE_NAME
private const val SERVER_DRIVE = su.afk.kemonos.download.inapp.InAppDownloader.SERVER_DRIVE_NAME

/** Как часто жаловаться, если место так и не освободилось. */
private const val STUCK_REPORT_MS = 30_000L
private const val MAX_TITLE_DIR_LEN = 32

/** Сколько ждать, пока предыдущая загрузка начнётся ([DownloadUtil.awaitPreviousStart]): дольше — загрузчик её отложил. */
private const val START_WAIT_MS = 5_000L
private const val START_POLL_MS = 100L

/** Промежуток после начала предыдущей загрузки: секунда, шаг опроса и разброс сети по дороге к серверу. */
private const val AFTER_START_MS = 1_200L

/** Всё, что ещё не кончилось: из этого считаются места ([slotUsage]). */
private const val ACTIVE_STATUSES =
    DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PAUSED

/**
 * Скачивает файл через системный DownloadManager.
 *
 * Один на процесс: в нём счёт мест и пауза, о которой просил сервер, — два
 * экземпляра считали бы каждый своё.
 */
@Singleton
internal class DownloadUtil @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val uiSetting: IUiSettingsReader,
    private val domainResolver: IDomainResolver,
    private val trackedDownloadsRepository: ITrackedDownloadsRepository,
    private val dispatchers: DispatcherProvider,
    private val staging: java.util.Optional<IDownloadStaging>,
    /** Lazy: раздатчик сам ставит загрузки через этот же класс. */
    private val feeder: dagger.Lazy<DownloadFeeder>,
    /** Загрузки очередей, которые качает само приложение ([enqueueQueueDownload]). */
    private val inApp: InAppDownloader,
    /** Ссылки вида `gdrive://`: их качает только [inApp]. */
    private val sources: java.util.Optional<su.afk.kemonos.download.api.IDownloadSourceResolver>,
    /** Pauses the servers asked for, as the app's own downloads heard them. */
    private val serverPauses: ServerPauses,
) : IDownloadUtil {

    /**
     * Ждёт места в системной очереди и выдерживает паузу перед запросом.
     *
     * Массовая загрузка автора отдавала системному загрузчику все файлы разом:
     * пятьсот семьдесят штук за восемь секунд. Тот качает их по собственному
     * разумению, так что источник получал залп из сотен запросов без пауз, и
     * большая часть возвращалась ошибкой — а держатель серверов просил
     * обратного. Не отданное ему в очередь не качается, поэтому придерживаем
     * здесь.
     */
    override suspend fun awaitDownloadSlot() = awaitSlot(ignoreHeldBack = false)

    /**
     * То же для очереди, чьи файлы качает само приложение: придержанная
     * системой загрузка место занимает, но очередь не останавливает. Правило
     * «ничего не отдавать, пока что-то придержано» — против залпа, когда
     * системный загрузчик отпустит всё разом; своё он не держит, а пять мест
     * так и остаются пятью. Без этого одна придержанная квотой системная
     * загрузка (одиночная или оставшаяся с прошлой версии) стопорила бы
     * очередь на полчаса.
     */
    override suspend fun awaitQueueSlot() =
        awaitSlot(ignoreHeldBack = staging.orElse(null)?.transfersInProcess() == true)

    override suspend fun awaitQueueSlot(url: String) =
        awaitSlot(ignoreHeldBack = staging.orElse(null)?.transfersInProcess() == true, server = serverOf(url))

    override fun serverPauseLeftMs(url: String?): Long =
        (pauseUntil(serverOf(url)) - System.currentTimeMillis()).coerceAtLeast(0L)

    /** The later of the two: what the app's own downloads heard, and what the system downloader's rows show. */
    private fun pauseUntil(server: String): Long = maxOf(cooldownOf(server).untilMs, serverPauses.untilMs(server))

    /** Which server a file comes from, for its pauses: links the resolver opens (Google Drive), or the source. */
    private fun serverOf(url: String?): String =
        if (url != null && sources.orElse(null)?.handles(url) == true) SERVER_DRIVE else SERVER_SOURCE

    private fun cooldownOf(server: String): ServerCooldown = cooldowns.getOrPut(server) { ServerCooldown() }

    private suspend fun awaitSlot(ignoreHeldBack: Boolean, server: String = SERVER_SOURCE) = gate.withLock {
        val settings = uiSetting.prefs.first()
        val cap = settings.downloadConcurrency.coerceIn(1, SourcePolitePolicy.MAX_ACTIVE_DOWNLOADS)

        var waitedMs = 0L

        while (true) {
            honourServerPause(server)
            if (hasRoom(cap, ignoreHeldBack)) {
                awaitPreviousStart()
                SourceRequestPacer.awaitTurn()
                /**
                 * Пока ждали своей очереди к серверу, место могла занять другая
                 * постановка — вторая очередь, перезапуск из списка. Без этой
                 * проверки обе проходили бы в одно и то же место.
                 */
                if (hasRoom(cap, ignoreHeldBack)) {
                    /** The next in-app download of a caller that waited here asks the server without a second wait ([takeGivenTurn]). */
                    turnsGiven.updateAndGet { minOf(it + 1, MAX_TURNS_GIVEN) }
                    break
                }
            }

            /**
             * Молча ждать нельзя.
             *
             * Однажды это уже встало намертво: ожидание не кончалось, воркер
             * исправно крутился, а наружу не выходило ни строчки — выглядело
             * так, будто система усыпила приложение в фоне.
             */
            if (waitedMs > 0 && waitedMs % STUCK_REPORT_MS == 0L) {
                val usage = slotUsage(loaderRows(ACTIVE_STATUSES), System.currentTimeMillis())
                android.util.Log.w(
                    "KemonosBulk",
                    "waiting ${waitedMs / 1000}s for a download slot: running=${usage.running} " +
                        "occupying=${usage.occupying} outstanding=${usage.outstanding} held back=${usage.deferred}",
                )
            }

            delay(SLOT_POLL_MS)
            waitedMs += SLOT_POLL_MS
        }
    }

    /**
     * Turns at the source that [awaitSlot] gave out and no in-app download has
     * used yet. Capped: a caller that waited and then gave up must not let
     * several later downloads skip their wait.
     */
    private val turnsGiven = java.util.concurrent.atomic.AtomicInteger(0)

    /** true: a caller waited for its slot (and its turn at the source) just before this download. */
    private fun takeGivenTurn(): Boolean = turnsGiven.getAndUpdate { (it - 1).coerceAtLeast(0) } > 0

    /**
     * Whether the system downloader may write into [root]. It writes only to
     * shared storage and to the app's folder there (Android/data/<package>);
     * the app's internal storage (/data/data/<package>/…) it refuses with
     * "Unsupported path".
     */
    private fun systemCanWrite(root: File): Boolean {
        val target = runCatching { root.canonicalFile }.getOrDefault(root.absoluteFile)
        return systemDownloaderCanWrite(target.path, context.dataDir.canonicalPath)
    }

    /**
     * Одна постановка за раз: проверка места, очередь к серверу и повторная
     * проверка у разных постановок не перемежаются.
     */
    private val gate = Mutex()

    /** Последняя загрузка, отданная загрузчику, и когда: от её начала отсчитывается следующая. */
    @Volatile
    private var lastHandedId = -1L

    @Volatile
    private var lastHandedAtMs = 0L

    /** Предыдущую загрузку застали ждущей старта дольше обычного: загрузчик её придерживал. */
    @Volatile
    private var heldBackId = -1L

    /**
     * Запрос уходит не в миг постановки, а когда загрузчик соберётся — через
     * 0–0,5 с, а придержанный системой — хоть через минуты. Отсчёт от постановки
     * давал серверу промежутки в 0,78 с, поэтому следующая постановка ждёт, пока
     * предыдущая загрузка в самом деле начнётся (перестанет ждать старта:
     * загрузчик отмечает это прямо перед запросом), и ещё [AFTER_START_MS] после
     * того.
     *
     * Когда именно она началась, видно не всегда: если её застали уже идущей,
     * отсчёт идёт с этой минуты — если её поставили только что или прежде
     * видели ждущей (придержанную отпустило, и она могла начаться только что).
     * Поставленная давно и сразу начатая отсчёта не держит.
     */
    private suspend fun awaitPreviousStart() {
        val id = lastHandedId
        if (id < 0) return
        var waitedMs = 0L
        while (statusOf(id) == DownloadManager.STATUS_PENDING) {
            if (waitedMs >= START_WAIT_MS) {
                /** Придержана: место не освободится, пока она не начнётся ([slotUsage]), — тогда и отсчитаем. */
                heldBackId = id
                return
            }
            delay(START_POLL_MS)
            waitedMs += START_POLL_MS
        }
        val wasHeld = heldBackId == id
        if (wasHeld) heldBackId = -1L
        val justStarted = waitedMs > 0 || wasHeld ||
            System.currentTimeMillis() - lastHandedAtMs < START_WAIT_MS
        if (justStarted) delay(AFTER_START_MS)
    }

    private suspend fun statusOf(id: Long): Int? = withContext(dispatchers.io) {
        if (inApp.isInApp(id)) return@withContext inApp.status(id)
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        runCatching {
            manager.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (c.moveToFirst()) c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else null
            }
        }.getOrNull()
    }

    /** Пауза, о которой просил сервер ([honourServerPause]). Трогается только под [gate]. */
    /** Per server ([serverOf]): Pawchive asking for a pause says nothing about Google. */
    private val cooldowns = java.util.concurrent.ConcurrentHashMap<String, ServerCooldown>()
    private val seenSignals = java.util.concurrent.ConcurrentHashMap<String, MutableSet<Long>>()

    /** Есть ли место прямо сейчас, без ожидания: для тех, кто отдаёт ждущие записи ([DownloadFeeder]). */
    override suspend fun hasRoomNow(): Boolean {
        val cap = uiSetting.prefs.first().downloadConcurrency.coerceIn(1, SourcePolitePolicy.MAX_ACTIVE_DOWNLOADS)
        return hasRoom(cap) && System.currentTimeMillis() >= pauseUntil(SERVER_SOURCE)
    }

    private suspend fun hasRoom(cap: Int, ignoreHeldBack: Boolean = false): Boolean {
        val usage = slotUsage(loaderRows(ACTIVE_STATUSES), System.currentTimeMillis())
        return hasDownloadRoom(
            occupying = usage.occupying,
            outstanding = usage.outstanding,
            cap = cap,
            maxOutstanding = MAX_OUTSTANDING,
            deferred = if (ignoreHeldBack) 0 else usage.deferred,
        )
    }

    /**
     * Строки загрузчика с этими статусами: только нашего приложения — чужие
     * загрузчик ему не показывает. Вместе со своими загрузками приложения: места
     * у сервера общие.
     */
    private suspend fun loaderRows(statuses: Int): List<LoaderRow> =
        systemRows(statuses) + inApp.rowsWithStatus(statuses)

    private suspend fun systemRows(statuses: Int): List<LoaderRow> = withContext(dispatchers.io) {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = runCatching {
            manager.query(DownloadManager.Query().setFilterByStatus(statuses))
        }.getOrNull() ?: return@withContext emptyList()
        cursor.use { c ->
            val id = c.getColumnIndex(DownloadManager.COLUMN_ID)
            val status = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val reason = c.getColumnIndex(DownloadManager.COLUMN_REASON)
            val modified = c.getColumnIndex(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)
            if (id < 0 || status < 0) return@withContext emptyList()
            buildList {
                while (c.moveToNext()) {
                    add(
                        LoaderRow(
                            id = c.getLong(id),
                            status = c.getInt(status),
                            reason = if (reason >= 0) c.getInt(reason) else 0,
                            lastModifiedMs = if (modified >= 0) c.getLong(modified) else 0L,
                        )
                    )
                }
            }
        }
    }

    /**
     * Сервер попросил сбавить ([slowDownSignals]) — выжидаем, сколько он
     * просил ([ServerCooldown]). Каждая просьба считается один раз.
     */
    private suspend fun honourServerPause(server: String = SERVER_SOURCE) {
        val now = System.currentTimeMillis()
        /**
         * The system downloader's rows only: it does not pass the server's
         * Retry-After on, so its "waiting to retry" rows are the signal. The
         * app's own downloads report what the server said ([ServerPauses]).
         */
        val rows = if (server == SERVER_SOURCE) {
            loaderRows(DownloadManager.STATUS_FAILED or DownloadManager.STATUS_PAUSED).filter { !inApp.isInApp(it.id) }
        } else {
            emptyList()
        }
        val seen = seenSignals.getOrPut(server) { java.util.Collections.synchronizedSet(HashSet()) }
        val signals = slowDownSignals(rows, seen, now)
        seen += signals.consumed
        val cooldown = cooldownOf(server)
        if (signals.slowDown && cooldown.asked(now, answeredAtMs = signals.latestMs)) {
            android.util.Log.i(
                "KemonosBulk",
                "$server asked to slow down: pausing ${(cooldown.untilMs - now) / 1000}s",
            )
        }
        val wait = pauseUntil(server) - System.currentTimeMillis()
        if (wait > 0) {
            if (wait > 1_000) android.util.Log.i("KemonosBulk", "$server asked for a pause: ${wait / 1000}s left")
            delay(wait)
        }
    }

    override suspend fun enqueueSystemDownload(
        url: String,
        fileName: String?,
        service: String?,
        creatorName: String?,
        postId: String?,
        postTitle: String?,
        postIndex: Int?,
        postPublished: String?,
        fileIndex: Int,
        overrideName: String?,
    ): Long {
        /**
         * `gdrive://` и подобные системный загрузчик не поймёт: их качает
         * загрузчик приложения — и при перезапуске из списка, и из очереди ожидания.
         */
        if (sources.orElse(null)?.handles(url) == true) {
            return enqueueInApp(url, fileName, service, creatorName, postId, postTitle, postIndex, postPublished, fileIndex, overrideName)
                ?: error("this build cannot fetch $url")
        }
        /**
         * The app keeps downloads in its internal storage (Pfile vault), where
         * the system downloader cannot write: single downloads, restarts from
         * the list and a creator's posts go through the app's own downloader,
         * like the queue's files.
         */
        staging.orElse(null)?.takeIf { s -> !systemCanWrite(s.root()) }?.let { s ->
            val id = enqueueInApp(
                url, fileName, service, creatorName, postId, postTitle, postIndex, postPublished, fileIndex, overrideName,
                stagingRoot = s.root(),
                turnTaken = takeGivenTurn(),
            )!!
            s.startedOutsideQueue()
            return id
        }
        val settings = uiSetting.prefs.first()

        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        val request = DownloadManager.Request(url.toUri())
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(!settings.downloadWifiOnly)
            .setAllowedOverRoaming(!settings.downloadWifiOnly)
            /**
             * Системный загрузчик представляется собой, а держатель файловых
             * серверов просил, чтобы было видно, чья это программа. Запрос
             * уходит из чужого процесса, поэтому заголовок ставим вручную.
             */
            .addRequestHeader(
                "User-Agent",
                SourcePolitePolicy.userAgent(
                    SourcePolitePolicy.APP_VERSION,
                    SourcePolitePolicy.CONTACT,
                ),
            )

        /**
         * Имя источника нужно только ради расширения: всё остальное задаёт
         * схема «номер поста / дата / заголовок / номер файла».
         */
        val resolvedFileName = overrideName?.takeIf { it.isNotBlank() }
            ?: DownloadFileName.build(
                postIndex = postIndex,
                published = postPublished,
                title = postTitle,
                fileIndex = fileIndex,
                originalName = fileName?.takeIf { it.isNotBlank() },
                url = url,
            )
        request.setTitle(resolvedFileName)

        val safeName = resolvedFileName
            .sanitizeFileName()
            .ifBlank { "download" }

        val subDir = buildSubDir(
            mode = settings.downloadFolderMode,
            addServiceName = settings.addServiceName,
            rootFolder = settings.downloadRootFolder,
            siteSlug = siteSlugOf(service),
            service = service,
            creatorName = creatorName,
            postId = postId,
            postTitle = postTitle,
        )

        val stagingRoot = staging.orElse(null)?.root()
        if (stagingRoot != null) {
            /** Личная папка приложения: в Downloads ничего не ложится, готовый файл переносит приложение. */
            val target = File(stagingRoot, "$subDir/$safeName")
            withContext(dispatchers.io) { target.parentFile?.mkdirs() }
            request.setDestinationUri(android.net.Uri.fromFile(target))
        } else {
            request.setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "$subDir/$safeName"
            )
        }

        val id = withContext(dispatchers.io) { downloadManager.enqueue(request) }
        /** Время — раньше номера: кто увидел новый номер, видит и его время. */
        lastHandedAtMs = System.currentTimeMillis()
        lastHandedId = id

        trackedDownloadsRepository.upsert(
            TrackedDownload(
                downloadId = id,
                url = url,
                /** Храним итоговое имя: по нему же пойдёт перезапуск. */
                fileName = resolvedFileName,
                service = service,
                creatorName = creatorName,
                postId = postId,
                postTitle = postTitle,
                createdAtMs = System.currentTimeMillis(),
            )
        )

        return id
    }

    override fun canFetchInApp(url: String): Boolean =
        staging.orElse(null)?.transfersInProcess() == true &&
            (sources.orElse(null)?.handles(url) == true || url.startsWith("http"))

    override suspend fun enqueueQueueDownload(
        url: String,
        fileName: String?,
        service: String?,
        creatorName: String?,
        postId: String?,
        postTitle: String?,
        postIndex: Int?,
        postPublished: String?,
        fileIndex: Int,
        overrideName: String?,
    ): Long = enqueueInApp(
        url, fileName, service, creatorName, postId, postTitle, postIndex, postPublished, fileIndex, overrideName,
        /** The turn its [awaitQueueSlot] took is this one's. */
        turnTaken = true.also { takeGivenTurn() },
    ) ?: enqueueSystemDownload(url, fileName, service, creatorName, postId, postTitle, postIndex, postPublished, fileIndex, overrideName)

    /** Своим загрузчиком во временную папку; null — эта сборка сама не качает. */
    private suspend fun enqueueInApp(
        url: String,
        fileName: String?,
        service: String?,
        creatorName: String?,
        postId: String?,
        postTitle: String?,
        postIndex: Int?,
        postPublished: String?,
        fileIndex: Int,
        overrideName: String?,
        stagingRoot: File? = staging.orElse(null)?.takeIf { it.transfersInProcess() }?.root(),
        /** The queue waits for its slot ([awaitQueueSlot]) right before, and with it for its turn at the source. */
        turnTaken: Boolean = true,
    ): Long? {
        if (stagingRoot == null) return null
        val settings = uiSetting.prefs.first()
        val resolvedFileName = overrideName?.takeIf { it.isNotBlank() } ?: DownloadFileName.build(
            postIndex = postIndex,
            published = postPublished,
            title = postTitle,
            fileIndex = fileIndex,
            originalName = fileName?.takeIf { it.isNotBlank() },
            url = url,
        )
        val safeName = resolvedFileName.sanitizeFileName().ifBlank { "download" }
        val subDir = buildSubDir(
            mode = settings.downloadFolderMode,
            addServiceName = settings.addServiceName,
            rootFolder = settings.downloadRootFolder,
            siteSlug = siteSlugOf(service),
            service = service,
            creatorName = creatorName,
            postId = postId,
            postTitle = postTitle,
        )
        /** Туда же, куда писал бы системный: готовое переносит приложение тем же путём. */
        val target = File(stagingRoot, "$subDir/$safeName")
        val id = inApp.enqueue(
            url = url,
            destination = target,
            title = resolvedFileName,
            wifiOnly = settings.downloadWifiOnly,
            turnTaken = turnTaken,
        )
        /** Время — раньше номера: кто увидел новый номер, видит и его время. */
        lastHandedAtMs = System.currentTimeMillis()
        lastHandedId = id

        trackedDownloadsRepository.upsert(
            TrackedDownload(
                downloadId = id,
                url = url,
                fileName = resolvedFileName,
                service = service,
                creatorName = creatorName,
                postId = postId,
                postTitle = postTitle,
                createdAtMs = System.currentTimeMillis(),
            )
        )
        return id
    }

    override suspend fun resumeInterrupted(ids: Collection<Long>): Int = inApp.resume(ids)

    override suspend fun resumeAllInterrupted(): Int = inApp.resumeAll()

    override fun appDownloadsRunning(): Boolean = inApp.running()

    override suspend fun isAlreadyOnDisk(
        url: String,
        fileName: String?,
        service: String?,
        creatorName: String?,
        postId: String?,
        postTitle: String?,
        postIndex: Int?,
        postPublished: String?,
        fileIndex: Int,
        overrideName: String?,
    ): Boolean = withContext(dispatchers.io) {
        val settings = uiSetting.prefs.first()
        val resolvedFileName = overrideName?.takeIf { it.isNotBlank() }
            ?: DownloadFileName.build(
                postIndex = postIndex,
                published = postPublished,
                title = postTitle,
                fileIndex = fileIndex,
                originalName = fileName?.takeIf { it.isNotBlank() },
                url = url,
            )
        val safeName = resolvedFileName.sanitizeFileName().ifBlank { "download" }
        val subDir = buildSubDir(
            mode = settings.downloadFolderMode,
            addServiceName = settings.addServiceName,
            rootFolder = settings.downloadRootFolder,
            siteSlug = siteSlugOf(service),
            service = service,
            creatorName = creatorName,
            postId = postId,
            postTitle = postTitle,
        )
        val relative = "$subDir/$safeName"
        staging.orElse(null)?.root()?.let { root ->
            val staged = File(root, relative)
            if (staged.isFile && staged.length() > 0L) return@withContext true
        }
        val inDownloads = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            relative,
        )
        if (inDownloads.isFile && inDownloads.length() > 0L) return@withContext true
        val aboveDownloads = File(Environment.getExternalStorageDirectory(), relative)
        if (aboveDownloads.isFile && aboveDownloads.length() > 0L) return@withContext true
        /**
         * Сборки, которые кладут файлы прямо в корень памяти, без папки
         * приложения: /storage/emulated/0/<автор>/<пост>/<имя>.
         */
        val atStorageRoot = File(Environment.getExternalStorageDirectory(), relative.substringAfter('/'))
        atStorageRoot.isFile && atStorageRoot.length() > 0L
    }

    /**
     * Файл из пачки ждёт места у загрузчика записью в списке («В очереди») и
     * уходит ему, когда место освободится ([DownloadFeeder]).
     *
     * Номер записи отрицательный: у загрузчика её ещё нет, а настоящие номера
     * он выдаёт с единицы.
     */
    override suspend fun enqueueWhenAllowed(
        url: String,
        fileName: String?,
        service: String?,
        creatorName: String?,
        postId: String?,
        postTitle: String?,
        postIndex: Int?,
        postPublished: String?,
        fileIndex: Int,
        overrideName: String?,
    ) {
        val resolvedFileName = overrideName?.takeIf { it.isNotBlank() }
            ?: DownloadFileName.build(
                postIndex = postIndex,
                published = postPublished,
                title = postTitle,
                fileIndex = fileIndex,
                originalName = fileName?.takeIf { it.isNotBlank() },
                url = url,
            )
        val now = System.currentTimeMillis()
        val order = placeholderSeq.incrementAndGet()
        trackedDownloadsRepository.upsert(
            TrackedDownload(
                downloadId = -(now * 1_000L + order % 1_000L),
                url = url,
                fileName = resolvedFileName,
                service = service,
                creatorName = creatorName,
                postId = postId,
                postTitle = postTitle,
                createdAtMs = now,
                lastStatus = DownloadManager.STATUS_PENDING,
                lastErrorLabel = WAITING_LABEL,
                /** Порядок ожидания: в пачке файлы уходят так, как их поставили. */
                lastSeenAtMs = now + order % 1_000L,
            )
        )
        feeder.get().kick()
    }

    private val placeholderSeq = java.util.concurrent.atomic.AtomicLong()

    /**
     * Слаг источника по сервису поста.
     *
     * Сервис однозначно указывает на источник (onlyfans -> coomer и т.д.),
     * поэтому сайт не надо тянуть через все вызовы загрузки отдельным полем.
     */
    private fun siteSlugOf(service: String?): String =
        domainResolver.selectedSiteByService(service.orEmpty()).slug
}

private fun buildSubDir(
    mode: DownloadFolderMode,
    addServiceName: Boolean,
    rootFolder: String,
    siteSlug: String,
    service: String?,
    creatorName: String?,
    postId: String?,
    postTitle: String?,
): String {
    val creator = creatorName.orEmpty().sanitizePathPart(MAX_CREATOR_LEN).ifBlank { "creator" }
    val pid = postId.orEmpty().sanitizePathPart(32).ifBlank { "post" }

    val titleRaw = postTitle.orEmpty()
    val title = titleRaw.sanitizePathPart(MAX_TITLE_DIR_LEN).ifBlank { "post" }

    // маленький стабильный суффикс, чтобы не было коллизий при обрезке
    val titleSuffix = titleRaw.stableSuffix(6)
    val titleWithSuffix = if (titleSuffix.isNotBlank()) "${title}_$titleSuffix" else title

    val core = when (mode) {
        DownloadFolderMode.SITE_CREATOR ->
            "${siteSlug.sanitizePathPart(MAX_SERVICE_LEN).ifBlank { "site" }}/$creator"

        DownloadFolderMode.CREATOR ->
            creator

        DownloadFolderMode.CREATOR_POST_ID ->
            "$creator/$pid"

        DownloadFolderMode.CREATOR_POST_TITLE_ID ->
            "$creator/${titleWithSuffix}_$pid"

        DownloadFolderMode.POST_ID ->
            pid

        DownloadFolderMode.POST_TITLE_ID ->
            "${titleWithSuffix}_$pid"
    }

    /**
     * В раскладке «сайт/автор» источник уже первым сегментом — второй раз
     * подписывать сервис незачем.
     */
    val root = rootFolder.sanitizePathPart(MAX_SERVICE_LEN).ifBlank { APP_DOWNLOAD_DIR }

    val prefix = if (addServiceName && mode != DownloadFolderMode.SITE_CREATOR) {
        val s = service.orEmpty().sanitizePathPart(MAX_SERVICE_LEN).ifBlank { "service" }
        "$root/$s"
    } else {
        root
    }

    return "$prefix/$core"
}

private fun String.stableSuffix(len: Int): String {
    val s = trim()
    if (s.isBlank()) return ""
    val h = s.hashCode().toUInt().toString(16)
    return h.take(len)
}

private fun String.sanitizePathPart(maxLen: Int): String =
    replace(Regex("""[\\/:*?"<>|]"""), "_")
        .replace(Regex("""[.\u2026]+"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(maxLen)


private fun guessFileNameFromUrl(url: String): String {
    val u = url.toUri()

    val fromQuery = u.getQueryParameter("f")
    if (!fromQuery.isNullOrBlank()) return fromQuery

    return u.lastPathSegment ?: "download"
}

/**
 * Windows-несовместимые и bad символы.
 *
 * Имя может быть путём внутри папки поста (`папка/вложенная/имя.ext` —
 * содержимое папки Google Drive): каждое звено чистится отдельно, пустые
 * и «.»/«..» выпадают, так что за папку поста путь не выйдет.
 */
internal fun String.sanitizeFileName(): String =
    split('/')
        .map { part ->
            part.replace(Regex("""[\\:*?"<>|]"""), "_")
                .replace("\n", " ")
                .replace("\r", " ")
                .trim()
                .trim('.')
                .trim()
                .take(120)
        }
        .filter { it.isNotEmpty() }
        .joinToString("/")
