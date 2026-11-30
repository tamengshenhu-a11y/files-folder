package su.afk.kemonos.download.inapp

import android.app.DownloadManager
import java.io.File

/**
 * Одна загрузка, которую качает само приложение ([InAppDownloader]).
 *
 * Поля — как у строки системного загрузчика: список загрузок, счёт мест и
 * перенос готового читают её так же.
 *
 * @param destination куда ляжет готовый файл; пока качается — рядом, с [PART_SUFFIX].
 * @param localPath где лежит готовый файл (если имя было занято — другое).
 * @param modifiedAtMs когда менялись статус или причина.
 */
internal data class InAppRow(
    val id: Long,
    val url: String,
    val destination: String,
    val title: String,
    val createdAtMs: Long,
    val wifiOnly: Boolean,
    val status: Int = DownloadManager.STATUS_PENDING,
    val reason: Int = 0,
    val totalBytes: Long = -1L,
    val doneBytes: Long = 0L,
    val localPath: String? = null,
    val modifiedAtMs: Long = createdAtMs,
) {
    val isFinal: Boolean
        get() = status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED

    val partFile: File get() = File(destination + PART_SUFFIX)
}

internal const val PART_SUFFIX = ".part"

/**
 * Журнал загрузок приложения: переживает смерть процесса и обновление.
 *
 * Строки только дописываются — постановка, смена статуса, удаление, — а при
 * чтении проигрываются по порядку. Ход загрузки (байты) не пишется: после
 * перезапуска его видно по недокачанному файлу.
 *
 * Не потокобезопасен сам по себе: [InAppDownloader] зовёт его под своим замком.
 */
internal class InAppTransferLog(private val file: File) {

    private var lines = 0

    /**
     * Все загрузки журнала. Недокончённые — то, что качалось, когда процесс
     * умер, — приходят на паузе ([DownloadManager.PAUSED_UNKNOWN]), с тем, что
     * успело докачаться: продолжит их очередь ([InAppDownloader.resume]).
     */
    fun load(): MutableMap<Long, InAppRow> {
        val rows = LinkedHashMap<Long, InAppRow>()
        lines = 0
        if (!file.isFile) return rows
        file.forEachLine(Charsets.UTF_8) { line ->
            lines++
            val parts = line.split('\t').map(::unescape)
            runCatching { apply(rows, parts) }
        }
        rows.replaceAll { _, row ->
            if (row.isFinal) {
                row
            } else {
                row.copy(
                    status = DownloadManager.STATUS_PAUSED,
                    reason = DownloadManager.PAUSED_UNKNOWN,
                    doneBytes = row.partFile.length(),
                )
            }
        }
        if (lines > rows.size * COMPACT_FACTOR + COMPACT_SLACK) rewrite(rows.values)
        return rows
    }

    fun added(row: InAppRow) = append(
        "A", row.id.toString(), row.createdAtMs.toString(), if (row.wifiOnly) "1" else "0",
        row.url, row.destination, row.title,
    )

    fun changed(row: InAppRow) = append(
        "S", row.id.toString(), row.status.toString(), row.reason.toString(), row.totalBytes.toString(),
        row.modifiedAtMs.toString(), row.localPath.orEmpty(),
    )

    fun removed(id: Long) = append("R", id.toString())

    /** Оставляет по строке на постановку и последний статус: журнал не растёт без конца. */
    fun compactIfLarge(rows: Collection<InAppRow>) {
        if (lines > rows.size * COMPACT_FACTOR + COMPACT_SLACK) rewrite(rows)
    }

    private fun rewrite(rows: Collection<InAppRow>) {
        val temp = File(file.path + ".tmp")
        temp.bufferedWriter(Charsets.UTF_8).use { out ->
            rows.forEach { row ->
                out.write(lineOf(listOf("A", row.id.toString(), row.createdAtMs.toString(), if (row.wifiOnly) "1" else "0", row.url, row.destination, row.title)))
                out.write(lineOf(listOf("S", row.id.toString(), row.status.toString(), row.reason.toString(), row.totalBytes.toString(), row.modifiedAtMs.toString(), row.localPath.orEmpty())))
            }
        }
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
        lines = rows.size * 2
    }

    private fun append(vararg fields: String) {
        file.parentFile?.mkdirs()
        java.io.FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { it.write(lineOf(fields.asList())) }
        lines++
    }

    private fun apply(rows: MutableMap<Long, InAppRow>, parts: List<String>) {
        when (parts.firstOrNull()) {
            "A" -> {
                val id = parts[1].toLong()
                rows[id] = InAppRow(
                    id = id,
                    url = parts[4],
                    destination = parts[5],
                    title = parts.getOrElse(6) { "" },
                    createdAtMs = parts[2].toLong(),
                    wifiOnly = parts[3] == "1",
                )
            }
            "S" -> {
                val id = parts[1].toLong()
                val row = rows[id] ?: return
                rows[id] = row.copy(
                    status = parts[2].toInt(),
                    reason = parts[3].toInt(),
                    totalBytes = parts[4].toLong(),
                    modifiedAtMs = parts[5].toLong(),
                    localPath = parts.getOrNull(6)?.takeIf { it.isNotEmpty() },
                )
            }
            "R" -> rows.remove(parts[1].toLong())
        }
    }

    private companion object {
        /** Сжимать, когда строк втрое больше, чем загрузок, и сверх того. */
        const val COMPACT_FACTOR = 3
        const val COMPACT_SLACK = 2_000

        fun lineOf(fields: List<String>): String = fields.joinToString("\t", postfix = "\n") { escape(it) }

        fun escape(value: String): String = buildString(value.length) {
            value.forEach { c ->
                when (c) {
                    '\\' -> append("\\\\")
                    '\t' -> append("\\t")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    else -> append(c)
                }
            }
        }

        fun unescape(value: String): String {
            if ('\\' !in value) return value
            val out = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\\' && i + 1 < value.length) {
                    when (value[i + 1]) {
                        't' -> out.append('\t')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        else -> out.append(value[i + 1])
                    }
                    i += 2
                } else {
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }
    }
}
