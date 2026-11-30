package su.afk.kemonos.storage.entity.download

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Файл, которого у источника больше нет.
 *
 * Старые посты теряют вложения: сервер отвечает 404, и так будет отвечать
 * всегда. Без этой записи каждая загрузка автора шла за ними заново — семь
 * десятков подряд на одном авторе, по запросу в секунду и молча.
 */
@Entity(
    tableName = "dead_source_files",
    indices = [Index(value = ["failedAtMs"])],
)
internal data class DeadSourceFileEntity(
    @PrimaryKey val url: String,

    /** Код, которым источник отказал: по нему видно, за что файл списан. */
    val httpCode: Int,
    val failedAtMs: Long,
)
