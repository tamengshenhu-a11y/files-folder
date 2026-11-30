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
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.selectedSiteByService
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import kotlinx.coroutines.withContext
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.net.SourcePolitePolicy
import su.afk.kemonos.utils.net.SourceRequestPacer
import javax.inject.Inject

private const val APP_DOWNLOAD_DIR = "Kemonos"
private const val MAX_CREATOR_LEN = 50
private const val MAX_SERVICE_LEN = 40
private const val SLOT_POLL_MS = 400L

/** Сколько заданий держим у загрузчика сверх качающихся. */
private const val MAX_OUTSTANDING = 25

/** Как часто жаловаться, если место так и не освободилось. */
private const val STUCK_REPORT_MS = 30_000L
private const val MAX_TITLE_DIR_LEN = 32
private const val SERVER_BACKOFF_MS = 30_000L

/**
 * Скачивает файл через системный DownloadManager.
 */
internal class DownloadUtil @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val uiSetting: IUiSettingsReader,
    private val domainResolver: IDomainResolver,
    private val trackedDownloadsRepository: ITrackedDownloadsRepository,
    private val dispatchers: DispatcherProvider,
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
    override suspend fun awaitDownloadSlot() {
        val settings = uiSetting.prefs.first()
        val cap = settings.downloadConcurrency.coerceIn(1, SourcePolitePolicy.MAX_ACTIVE_DOWNLOADS)
        backoffIfServerAsked()

        var waitedMs = 0L

        while (true) {
            val counts = downloadCounts()

            if (hasDownloadRoom(
                    running = counts.running,
                    outstanding = counts.outstanding,
                    cap = cap,
                    maxOutstanding = MAX_OUTSTANDING,
                )
            ) {
                break
            }

            /**
             * Молча ждать нельзя.
             *
             * Однажды это уже встало намертво: ожидание не кончалось, воркер
             * исправно крутился, а наружу не выходило ни строчки — выглядело
             * так, будто система усыпила приложение в фоне.
             */
            if (waitedMs > 0 && waitedMs % STUCK_REPORT_MS == 0L) {
                android.util.Log.w(
                    "KemonosBulk",
                    "waiting ${waitedMs / 1000}s for a download slot: " +
                        "running=${counts.running} outstanding=${counts.outstanding}",
                )
            }

            delay(SLOT_POLL_MS)
            waitedMs += SLOT_POLL_MS
        }

        SourceRequestPacer.awaitTurn()
    }

    /**
     * Что сейчас у системного загрузчика нашего.
     *
     * Считать обе величины приходится порознь. Просьба держателя серверов — про
     * одновременные загрузки, то есть про те, что действительно идут: лежащая
     * в очереди ничего у него не просит и места среди пяти занимать не должна.
     * Считая их вместе, подготовка однажды встала навсегда — пять штук,
     * которые загрузчик отложил, выглядели как пять качающихся.
     *
     * Общее число всё же ограничено, но куда слабее: вываливать в системную
     * очередь тысячи заданий незачем.
     */
    private suspend fun downloadCounts(): DownloadCounts = withContext(dispatchers.io) {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        fun count(statuses: Int): Int = runCatching {
            manager.query(DownloadManager.Query().setFilterByStatus(statuses))?.use { it.count }
        }.getOrNull() ?: 0

        DownloadCounts(
            running = count(DownloadManager.STATUS_RUNNING),
            outstanding = count(DownloadManager.STATUS_PENDING or DownloadManager.STATUS_RUNNING),
        )
    }

    private data class DownloadCounts(val running: Int, val outstanding: Int)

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

        request.setDestinationInExternalPublicDir(
            Environment.DIRECTORY_DOWNLOADS,
            "$subDir/$safeName"
        )

        val id = withContext(dispatchers.io) { downloadManager.enqueue(request) }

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
        val inDownloads = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            relative,
        )
        if (inDownloads.isFile && inDownloads.length() > 0L) return@withContext true
        val aboveDownloads = File(Environment.getExternalStorageDirectory(), relative)
        aboveDownloads.isFile && aboveDownloads.length() > 0L
    }

    /**
     * 429 и 503 просят подождать. Ждём один раз на окно, а не перед каждым файлом:
     * иначе одна ошибка растянула бы очередь на десятки минут.
     */
    private suspend fun backoffIfServerAsked() {
        val now = System.currentTimeMillis()
        if (now < backedOffUntilMs) {
            delay(backedOffUntilMs - now)
            return
        }
        if (!serverAskedToSlowDown()) return
        backedOffUntilMs = now + SERVER_BACKOFF_MS
        delay(SERVER_BACKOFF_MS)
    }

    private fun serverAskedToSlowDown(): Boolean {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = runCatching {
            manager.query(DownloadManager.Query().setFilterByStatus(DownloadManager.STATUS_FAILED))
        }.getOrNull() ?: return false
        cursor.use {
            val reason = it.getColumnIndex(DownloadManager.COLUMN_REASON)
            if (reason < 0) return false
            while (it.moveToNext()) {
                val code = it.getInt(reason)
                if (code == 429 || code == 503) return true
            }
        }
        return false
    }

    private var backedOffUntilMs = 0L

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

/** Windows-несовместимые и bad символы */
private fun String.sanitizeFileName(): String =
    replace(Regex("""[\\/:*?"<>|]"""), "_")
        .replace("\n", " ")
        .replace("\r", " ")
        .trim()
        .take(120)
