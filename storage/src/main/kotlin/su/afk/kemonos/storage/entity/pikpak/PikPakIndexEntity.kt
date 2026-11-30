package su.afk.kemonos.storage.entity.pikpak

import androidx.room.Entity
import androidx.room.Index

/**
 * Содержимое папок PikPak, каким его подтвердил сервер.
 *
 * Ключ составной: одно и то же имя файла живёт в папках разных авторов.
 */
@Entity(
    tableName = "pikpak_index",
    primaryKeys = ["remotePath", "fileName"],
    indices = [
        Index(value = ["remotePath"]),
        Index(value = ["remotePath", "fileName"]),
    ],
)
internal data class PikPakIndexEntity(
    val remotePath: String,
    val fileName: String,
    val fileId: String?,
    val sizeBytes: Long,
    val kind: String?,
    val phase: String?,
    val verifiedAtMs: Long,
    /** Не null — файл пропал из папки: следующая загрузка зальёт его заново. */
    val deletedAtMs: Long?,
)
