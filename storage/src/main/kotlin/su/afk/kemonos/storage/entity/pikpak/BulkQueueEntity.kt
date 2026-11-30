package su.afk.kemonos.storage.entity.pikpak

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Заявка на массовую загрузку автора. */
@Entity(tableName = "bulk_download_queue")
internal data class BulkQueueEntity(
    @PrimaryKey val key: String,
    val service: String,
    val creatorId: String,
    val creatorName: String,
    val zipFlat: Boolean,
    val createdAtMs: Long,

    /**
     * Метки через перевод строки: в самих метках его быть не может.
     *
     * Пусто — ограничения нет, берётся весь автор.
     */
    val tags: String = "",
)
