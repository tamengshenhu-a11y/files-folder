package su.afk.kemonos.storage.entity.pikpak

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Очередь конвейера «источник → локальный файл → PikPak».
 *
 * Ключ строковый и детерминированный (см. PikPakTransferId), поэтому повторное
 * нажатие «отправить пост» не плодит дубликаты, а переиспользует запись.
 */
@Entity(
    tableName = "pikpak_transfers",
    indices = [
        Index(value = ["createdAtMs"]),
        Index(value = ["status"]),
    ]
)
internal data class PikPakTransferEntity(
    @PrimaryKey val id: String,
    val sourceUrl: String,
    val fileName: String,
    val remotePath: String,
    val site: String?,
    val service: String?,
    val creatorName: String?,
    val postId: String?,
    val postTitle: String?,
    /** Имя константы [su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus]. */
    val status: String,
    val localUri: String?,
    val sizeBytes: Long,
    val progressBytes: Long,
    val gcid: String?,
    val remoteFileId: String?,
    val instantUpload: Boolean,
    val errorMessage: String?,
    val attempt: Int,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)
