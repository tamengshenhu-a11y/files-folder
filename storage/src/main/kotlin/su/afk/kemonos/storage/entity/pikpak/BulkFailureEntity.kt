package su.afk.kemonos.storage.entity.pikpak

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Пост, который не удалось забрать целиком. */
@Entity(
    tableName = "bulk_download_failures",
    indices = [Index(value = ["failedAtMs"])],
)
internal data class BulkFailureEntity(
    @PrimaryKey val id: String,
    val service: String,
    val creatorName: String,
    val postId: String,
    val postTitle: String,
    val reason: String,
    val permanent: Boolean,
    val failedAtMs: Long,
)
