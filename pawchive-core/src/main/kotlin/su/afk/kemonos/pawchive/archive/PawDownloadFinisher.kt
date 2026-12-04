package su.afk.kemonos.pawchive.archive

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import su.afk.kemonos.download.api.IDownloadRows
import su.afk.kemonos.download.api.IDownloadStaging
import su.afk.kemonos.pawchive.download.PawFileLedger
import su.afk.kemonos.pawchive.storage.relativeUnder
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.pawchive.storage.pathAboveDownloads
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import java.io.File
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/** Текст поста по его номеру — для пароля архива; null — нет или не нужен. */
typealias PostTexts = suspend (postId: String) -> String?

/**
 * Дожидается системных загрузок, переносит их на уровень выше Downloads
 * и распаковывает архивы.
 */
@Singleton
class PawDownloadFinisher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val tracked: ITrackedDownloadsRepository,
    private val settings: PawSettingsStore,
    private val handler: Optional<PawArchiveHandler>,
    private val ledger: PawFileLedger,
    private val staging: Optional<IDownloadStaging>,
    /** Строки загрузок у обоих загрузчиков: системного и своего ([su.afk.kemonos.download.api.IDownloadUtil.enqueueQueueDownload]). */
    private val downloads: IDownloadRows,
    /** Своё место для готовых файлов вместо общей памяти ([PawSaveTarget]). */
    private val saveTarget: Optional<su.afk.kemonos.pawchive.storage.PawSaveTarget>,
) {

    /** Загрузки, которые уже перенесены и распакованы: [settle] и [sweepFinished] не делают это дважды. */
    private val handled: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Готовые загрузки, чьих файлов во временной папке уже нет: их перенесли
     * раньше. Обход их больше не смотрит. Без этого каждый запуск очереди —
     * даже одного поста — проверял на диске каждую строку списка: на S26
     * 5 600 строк, по запросу к общему хранилищу на каждую.
     *
     * Номер → время строки: перезапущенная из списка строка меняет время и
     * снова смотрится.
     */
    private val settledEarlier = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /** Загрузки, чей архив ждёт пароля, кто бы из двоих его ни распаковывал. */
    private val passwordWaiting: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Перенос и распаковка одного файла идут по одному: [settle] дожидается [sweepFinished] и наоборот. */
    private val placing = Mutex()

    /** Распаковки, которые идут прямо сейчас: оборванную обновлением [resumeInterrupted] доведёт. */
    private val journal = PawUnpackJournal(File(context.filesDir, "paw-unpack-pending.txt"))

    suspend fun settle(
        downloadIds: List<Long>,
        textsByPost: Map<String, String>,
        stillCurrent: () -> Boolean = { true },
    ): Int = settleWith(downloadIds, { postId -> textsByPost[postId] }, stillCurrent)

    /**
     * Дожидается этих загрузок и доводит каждую до места.
     *
     * @param textsFor текст поста для поиска пароля архива; null — не нужен.
     */
    suspend fun settleWith(
        downloadIds: List<Long>,
        textsFor: PostTexts,
        stillCurrent: () -> Boolean = { true },
    ): Int {
        if (downloadIds.isEmpty()) return 0
        val waiting = downloadIds.toMutableSet()
        val missing = mutableMapOf<Long, Int>()
        var passwordNeeded = 0
        /**
         * Ждём, пока что-то движется: без движения дольше [MAX_IDLE_SPINS]
         * опросов (часы) — бросаем, остальное доведёт [sweepFinished]. Прежде
         * предел был на всё ожидание, и большая очередь, которую система
         * придерживала, заканчивалась, не дождавшись своих файлов.
         */
        var idle = 0
        var lastBytes = -1L
        while (waiting.isNotEmpty() && idle < MAX_IDLE_SPINS) {
            if (!stillCurrent()) return passwordNeeded
            val rows = runCatching { downloads.rows(waiting) }.getOrDefault(emptyMap())
            /** Only the rows that finished: the tracked list keeps thousands, and this runs every few seconds. */
            val done = rows.filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys
            val urlById = if (done.isNotEmpty()) {
                tracked.byIds(done).associate { it.downloadId to it.url }
            } else {
                emptyMap()
            }
            val finished = mutableListOf<Long>()
            for (id in waiting) {
                val row = rows[id]
                if (row == null) {
                    val seen = missing.getOrDefault(id, 0) + 1
                    missing[id] = seen
                    if (seen >= MISSING_LIMIT) finished += id
                    continue
                }
                missing.remove(id)
                when (row.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        ledger.record(urlById[id])
                        place(id, localFileOf(row.localUri), textsFor)
                        /** Считается и тогда, когда файл раньше довёл [sweepFinished]. */
                        if (id in passwordWaiting) passwordNeeded++
                        finished += id
                    }
                    DownloadManager.STATUS_FAILED -> finished += id
                }
            }
            waiting.removeAll(finished.toSet())
            if (waiting.isEmpty()) break
            val bytes = rows.values.sumOf { it.bytesSoFar.coerceAtLeast(0L) }
            idle = if (finished.isNotEmpty() || bytes != lastBytes) 0 else idle + 1
            lastBytes = bytes
            delay(POLL_MS)
        }
        return passwordNeeded
    }

    /**
     * Один проход по загрузкам очереди: докачанные — на место, сразу.
     *
     * Очередь большого автора отдаёт файлы загрузчику, пока те качаются, —
     * часами. Прежде она переносила их только после того, как отдаст все, и
     * до тех пор готовые лежали во временной папке приложения, невидимые ни
     * здесь, ни в файловом менеджере: на S26 их набралось 116, а появлялись они
     * разом — после обновления приложения или когда система его убивала.
     *
     * @return сколько файлов перенесено.
     */
    suspend fun placeReady(downloadIds: Collection<Long>, textsFor: PostTexts): Int {
        val ids = downloadIds.filter { it >= 0 && it !in handled }
        if (ids.isEmpty()) return 0
        val ready = ids.chunked(QUERY_CHUNK).flatMap { chunk ->
            runCatching { downloads.rows(chunk) }.getOrDefault(emptyMap()).values
                .filter { it.status == DownloadManager.STATUS_SUCCESSFUL }
                .map { it.id to localFileOf(it.localUri) }
        }
        if (ready.isEmpty()) return 0
        val urlById = tracked.byIds(ready.map { it.first }).associate { it.downloadId to it.url }
        var moved = 0
        ready.forEach { (id, local) ->
            ledger.record(urlById[id])
            if (place(id, local, textsFor)) moved++
        }
        return moved
    }

    /**
     * Доводит до места всё, что системный загрузчик уже докачал без [settle]:
     * перезапущенное из списка загрузок, доехавшее после смерти процесса или
     * после отмены очереди. Отмечает в [PawFileLedger], переносит из
     * временной папки (или Downloads) и распаковывает.
     *
     * @param skip загрузки, которые перенесёт их очередь — с текстами постов.
     * @param placeFiles false — только отметить, ничего не переносить.
     * @param archivesToo false — архивы оставить: идёт очередь, и свои она
     * распакует сама, с текстами постов для паролей. Картинки и видео пароля
     * не ждут и переносятся сразу.
     * @return сколько файлов перенесено.
     */
    suspend fun sweepFinished(
        skip: Set<Long> = emptySet(),
        placeFiles: Boolean = true,
        archivesToo: Boolean = true,
    ): Int {
        /** Уже доведённые в этом процессе ни отмечать, ни переносить не нужно: их тысячи. */
        val items = tracked.observeAll().first()
            .filter { it.downloadId >= 0 && it.downloadId !in handled }
        if (items.isEmpty()) return 0
        /** Что лежит во временной папке — одним обходом, а не по запросу на строку. */
        val stagingRoot = staging.orElse(null)?.root()?.absoluteFile
        val stagingPrefix = stagingRoot?.path?.trimEnd(File.separatorChar)?.plus(File.separator)
        val staged: Set<String> = stagingRoot?.takeIf { it.isDirectory }
            ?.walkTopDown()?.filter { it.isFile }?.mapTo(HashSet()) { it.absolutePath }
            .orEmpty()
        var moved = 0
        items.chunked(QUERY_CHUNK).forEach { chunk ->
            val urlById = chunk.associate { it.downloadId to it.url }
            val rows = runCatching { downloads.rows(chunk.map { it.downloadId }) }.getOrNull() ?: return@forEach
            val done = rows.values
                .filter { it.status == DownloadManager.STATUS_SUCCESSFUL && settledEarlier[it.id] != it.lastModifiedMs }
                .map { row ->
                    ledger.record(urlById[row.id])
                    Triple(row.id, localFileOf(row.localUri), row.lastModifiedMs)
                }
            if (!placeFiles) return@forEach
            done.forEach { (id, local, modified) ->
                if (id in skip) return@forEach
                val path = local?.absolutePath
                val waiting = when {
                    path == null -> false
                    stagingPrefix != null && path.startsWith(stagingPrefix) -> path in staged
                    else -> local.isFile && isWaitingToMove(local)
                }
                if (!waiting) {
                    settledEarlier[id] = modified
                    return@forEach
                }
                if (local == null) return@forEach
                if (!archivesToo && isArchive(local)) return@forEach
                if (id in handled) return@forEach
                if (place(id, local, NO_TEXTS)) moved++
            }
        }
        return moved
    }

    /**
     * Файлы этих ссылок, которые прошлый запуск той же очереди уже отдал
     * загрузчику и которые ещё не на месте ([pickUnfinished]).
     *
     * Обновление приложения убивает процесс, но не загрузчик: он докачивает
     * своё, а ждать, переносить и распаковывать эти файлы, кроме нового
     * запуска очереди, некому. Сам запуск их пропустил бы — ссылки уже в
     * списке загрузок.
     *
     * @return id загрузки по ссылке без `?…`.
     */
    suspend fun unfinishedFor(urls: Collection<String>): Map<String, Long> {
        if (urls.isEmpty()) return emptyMap()
        val wanted = urls.mapTo(HashSet()) { it.substringBefore('?') }
        val candidates = tracked.observeAll().first()
            .filter { it.url.substringBefore('?') in wanted && it.downloadId !in handled }
        if (candidates.isEmpty()) return emptyMap()
        val rows = HashMap<Long, DownloaderRow>()
        candidates.chunked(QUERY_CHUNK).forEach { chunk ->
            val found = runCatching { downloads.rows(chunk.map { it.downloadId }.filter { it >= 0 }) }.getOrNull() ?: return@forEach
            found.values.forEach { row ->
                val local = if (row.status == DownloadManager.STATUS_SUCCESSFUL) localFileOf(row.localUri) else null
                rows[row.id] = DownloaderRow(
                    status = row.status,
                    waitingToMove = local != null && local.isFile && isWaitingToMove(local),
                )
            }
        }
        return pickUnfinished(urls, candidates, rows)
    }

    /**
     * Распаковывает заново то, что оборвали обновление или падение ([PawUnpackJournal]).
     *
     * @param textsByPost тексты постов для паролей, как у [settle].
     * @param onlyPosts только загрузки этих постов; null — все.
     * @return сколько архивов распаковано заново.
     */
    suspend fun resumeInterrupted(
        textsByPost: Map<String, String> = emptyMap(),
        onlyPosts: Set<String>? = null,
    ): Int {
        val pending = journal.entries()
        if (pending.isEmpty()) return 0
        val postById = if (onlyPosts == null) emptyMap() else tracked.byIds(pending.keys)
            .associate { it.downloadId to it.postId }
        var resumed = 0
        pending.forEach { (id, path) ->
            if (onlyPosts != null && postById[id] !in onlyPosts) return@forEach
            placing.withLock {
                /** Пока ждали замок, его могла закончить идущая распаковка. */
                if (!journal.contains(id)) return@withLock
                val archive = File(path)
                if (!archive.isFile) {
                    journal.remove(id)
                    return@withLock
                }
                handled += id
                if (unpackJournaled(id, archive) { postId -> textsByPost[postId] }) passwordWaiting += id
                resumed++
            }
        }
        return resumed
    }

    /** Посты, чью распаковку оборвали: очереди нужны их тексты, чтобы найти пароль. */
    suspend fun interruptedPosts(): Set<String> {
        val pending = journal.entries()
        if (pending.isEmpty()) return emptySet()
        return tracked.byIds(pending.keys)
            .mapNotNullTo(HashSet()) { it.postId }
    }

    /**
     * Переносит одну готовую загрузку в папку сохранения и распаковывает, один раз.
     *
     * Файл, который не удалось вынести из временной папки приложения (нет
     * доступа ко всем файлам), остаётся необработанным: его перенесёт и
     * распакует следующий [sweepFinished], а не распакует там, где его никто
     * не увидит.
     *
     * @return перенесён ли файл.
     */
    private suspend fun place(id: Long, local: File?, textsFor: PostTexts): Boolean = placing.withLock {
        if (id in handled) return@withLock false
        val startedAt = System.currentTimeMillis()
        val file = relocate(local) ?: local ?: return@withLock false
        if (isStaged(file)) return@withLock false
        handled += id
        val target = saveTarget.orElse(null)
        target?.onPlacing(file)
        try {
            if (unpackJournaled(id, file, textsFor)) passwordWaiting += id
        } finally {
            target?.onPlaced(file)
        }
        announce(file, startedAt)
        file != local
    }

    private val _placed = MutableStateFlow(0L)

    /** Растёт с каждым файлом, доведённым до места. */
    val placed: StateFlow<Long> = _placed.asStateFlow()

    private val _arrivals = MutableSharedFlow<File>(
        extraBufferCapacity = 256,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    /**
     * Каждый файл, доведённый до места (перенесённый или распакованный
     * архив), — для экранов, что показывают папку сохранения: по пути они
     * решают, касается ли он того, что на экране.
     */
    val arrivals: SharedFlow<File> = _arrivals.asSharedFlow()

    /**
     * Перенесённое и распакованное — системе: файловый менеджер, галерея и
     * «Недавние» берут файлы из её указателя, а файл, записанный мимо него,
     * появлялся там только после случайной пересканировки.
     *
     * В указатель уходят сам файл (или его место, если архив после распаковки
     * удалён) и всё, что появилось рядом и в папках рядом за время работы.
     */
    private fun announce(file: File, sinceMs: Long) {
        _placed.value = _placed.value + 1
        _arrivals.tryEmit(file)
        /** Своя папка приложения ([PawSaveTarget]) — не для галереи и файлового менеджера. */
        if (saveTarget.isPresent) return
        val folder = file.parentFile ?: return
        val fresh = runCatching {
            folder.walkTopDown().maxDepth(ANNOUNCE_DEPTH)
                .filter { it.isFile && it.lastModified() >= sinceMs - CLOCK_SLACK_MS }
                .map { it.absolutePath }
                .take(ANNOUNCE_LIMIT)
                .toList()
        }.getOrDefault(emptyList())
        val paths = (fresh + file.absolutePath).distinct()
        runCatching { android.media.MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null) }
    }

    private fun isArchive(file: File): Boolean {
        val kind = su.afk.kemonos.pawchive.download.PawFileKind.classify(file.name, file.path)
        return kind == su.afk.kemonos.pawchive.download.PawFileKind.ZIP ||
            kind == su.afk.kemonos.pawchive.download.PawFileKind.RAR ||
            kind == su.afk.kemonos.pawchive.download.PawFileKind.SEVEN_Z
    }

    /**
     * [finishFile] с записью в [journal] на время работы.
     *
     * Запись снимается, когда распаковка кончилась — удачно или ошибкой. Не
     * снимается при отмене и, конечно, при смерти процесса: такой архив
     * доведёт [resumeInterrupted].
     */
    private suspend fun unpackJournaled(id: Long, file: File, textsFor: PostTexts): Boolean {
        journal.add(id, file)
        val passwordNeeded = try {
            finishFile(id, file, textsFor)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            journal.remove(id)
            throw error
        }
        journal.remove(id)
        return passwordNeeded
    }

    private fun localFileOf(uri: String?): File? = uri?.let {
        runCatching { android.net.Uri.parse(it).path?.let(::File) }.getOrNull()
    }

    /** Лежит там, откуда файлы ещё нужно перенести: во временной папке или в Downloads. */
    private fun isWaitingToMove(file: File): Boolean = moveBases().any { relativeUnder(it, file) != null }

    /** Лежит во временной папке приложения, которую видит только оно само. */
    private fun isStaged(file: File): Boolean =
        staging.orElse(null)?.root()?.let { relativeUnder(it, file) != null } == true

    private fun moveBases(): List<File> = listOfNotNull(
        staging.orElse(null)?.root(),
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
    )

    suspend fun retryPassword(downloadId: Long, password: String): Boolean {
        val note = tracked.byIds(listOf(downloadId)).firstOrNull()
            ?.lastErrorLabel
            ?: return false
        val path = note.removePrefix(PASSWORD_PREFIX).trim()
        val archive = File(path)
        if (!archive.isFile) return false
        val outcome = extract(
            archive = archive,
            texts = emptyList(),
            deleteArchive = settings.read().deleteArchiveAfterExtract,
            extraPasswords = listOf(password),
        )
        if (outcome is ExtractOutcome.Extracted) {
            passwordWaiting -= downloadId
            tracked.updateRuntimeState(downloadId, null, null, null, System.currentTimeMillis())
            return true
        }
        return false
    }

    private suspend fun finishFile(id: Long, file: File, textsFor: PostTexts): Boolean {
        /** One row, not the whole list: this runs for every finished file. */
        val item = tracked.byIds(listOf(id)).firstOrNull()
        /** Текст поста нужен только архиву: картинке незачем ходить за комментариями. */
        val postText = if (isArchive(file)) item?.postId?.let { textsFor(it) } else null
        val texts = listOfNotNull(item?.postTitle, postText)
        return when (val outcome = extract(file, texts, settings.read().deleteArchiveAfterExtract, emptyList())) {
            is ExtractOutcome.PasswordNeeded -> {
                tracked.updateRuntimeState(
                    downloadId = id,
                    lastStatus = DownloadManager.STATUS_SUCCESSFUL,
                    lastReason = null,
                    lastErrorLabel = PASSWORD_PREFIX + file.absolutePath,
                    lastSeenAtMs = System.currentTimeMillis(),
                )
                true
            }
            else -> false
        }
    }

    private suspend fun extract(
        archive: File,
        texts: List<String>,
        deleteArchive: Boolean,
        extraPasswords: List<String>,
    ): ExtractOutcome {
        val custom = handler.orElse(null)
            ?: return PawArchiveExtractor.extract(archive, texts, deleteArchive, extraPasswords)
        return custom.handle(archive, texts, extraPasswords, deleteArchive)
    }

    private fun relocate(source: File?): File? {
        if (source == null || !source.isFile) return source
        val target = saveTarget.orElse(null)
        if (!(target?.canPlace() ?: PawStorage.canWriteSharedRoot())) return source
        val relative = moveBases().firstNotNullOfOrNull { base -> relativeUnder(base, source) } ?: return source
        val rootName = relative.replace('\\', '/').substringBefore('/').trim()
        val rest = pathAboveDownloads(relative, rootName) ?: return source
        val into = target?.finalRoot(rootName) ?: PawStorage.finalRoot(rootName, settings.read().placeAtStorageRoot)
        return PawStorage.moveWithoutOverwrite(source, File(into, rest)) ?: source
    }

    companion object {
        const val PASSWORD_PREFIX = "password-needed:"
        private const val POLL_MS = 2_000L
        /** Два часа без движения ([settleWith]). */
        private const val MAX_IDLE_SPINS = 3_600
        private const val MISSING_LIMIT = 5
        private const val QUERY_CHUNK = 400
        private const val ANNOUNCE_DEPTH = 2
        private const val ANNOUNCE_LIMIT = 2_000
        private const val CLOCK_SLACK_MS = 2_000L
        private val NO_TEXTS: PostTexts = { null }
    }
}
