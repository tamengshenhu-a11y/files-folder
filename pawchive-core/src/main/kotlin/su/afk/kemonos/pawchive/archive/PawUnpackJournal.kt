package su.afk.kemonos.pawchive.archive

import android.app.DownloadManager
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import java.io.File

/**
 * Что сейчас распаковывается — на диске.
 *
 * Обновление приложения или падение посреди распаковки убивают процесс, а
 * архив к этому времени уже перенесён из временной папки: ни один обход на
 * него больше не посмотрит. Запись остаётся, и
 * [PawDownloadFinisher.resumeInterrupted] распаковывает его заново — уже
 * записанные файлы распаковщик при этом пропускает.
 *
 * Строка на загрузку: `<id>\t<путь>`. Обычно файл пуст или его нет вовсе.
 */
class PawUnpackJournal(private val file: File) {

    @Synchronized
    fun add(downloadId: Long, archive: File) {
        write(read() + (downloadId to archive.absolutePath))
    }

    @Synchronized
    fun remove(downloadId: Long) {
        val now = read()
        if (downloadId in now) write(now - downloadId)
    }

    @Synchronized
    fun contains(downloadId: Long): Boolean = downloadId in read()

    @Synchronized
    fun entries(): Map<Long, String> = read()

    private fun read(): Map<Long, String> = runCatching {
        if (!file.isFile) emptyMap() else file.readLines().mapNotNull(::parseLine).toMap()
    }.getOrDefault(emptyMap())

    private fun write(entries: Map<Long, String>) {
        runCatching {
            if (entries.isEmpty()) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val next = File(file.parentFile, file.name + ".tmp")
            next.writeText(entries.entries.joinToString("") { (id, path) -> "$id\t$path\n" })
            if (!next.renameTo(file)) {
                file.writeText(next.readText())
                next.delete()
            }
        }
    }

    companion object {
        internal fun parseLine(line: String): Pair<Long, String>? {
            val id = line.substringBefore('\t').trim().toLongOrNull() ?: return null
            val path = line.substringAfter('\t', "").takeIf { it.isNotBlank() } ?: return null
            return id to path
        }
    }
}

/**
 * Что известно о загрузке у системного загрузчика.
 *
 * @param waitingToMove файл скачан, но всё ещё лежит там, откуда его
 * переносят: во временной папке приложения или в Downloads.
 */
data class DownloaderRow(val status: Int, val waitingToMove: Boolean)

/**
 * Загрузки этих ссылок, которые ещё не на месте: ждут очереди, качаются, на
 * паузе — или уже скачаны, но не перенесены. На ссылку берётся самая поздняя
 * запись списка. Неудачные и уже перенесённые не в счёт: первые ставятся
 * заново из списка загрузок, вторые уже на месте.
 *
 * @param urls ссылки очереди; часть после `?` не различается.
 * @param rows состояние у загрузчика; записи без строки там не в счёт.
 * @return id загрузки по ссылке без `?…`.
 */
fun pickUnfinished(
    urls: Collection<String>,
    tracked: List<TrackedDownload>,
    rows: Map<Long, DownloaderRow>,
): Map<String, Long> {
    val wanted = urls.mapTo(HashSet()) { it.substringBefore('?') }
    return tracked
        .filter { it.url.substringBefore('?') in wanted }
        .groupBy { it.url.substringBefore('?') }
        .mapNotNull { (url, items) ->
            val latest = items.maxWith(compareBy<TrackedDownload>({ it.createdAtMs }, { it.downloadId }))
            val row = rows[latest.downloadId] ?: return@mapNotNull null
            val open = row.status == DownloadManager.STATUS_PENDING ||
                row.status == DownloadManager.STATUS_RUNNING ||
                row.status == DownloadManager.STATUS_PAUSED
            val notMovedYet = row.status == DownloadManager.STATUS_SUCCESSFUL && row.waitingToMove
            if (open || notMovedYet) url to latest.downloadId else null
        }
        .toMap()
}
