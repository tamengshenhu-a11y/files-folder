package su.afk.kemonos.storage.entity.pikpak

import androidx.room.Entity
import androidx.room.Index

/**
 * Чем кончилась попытка распаковать архив поста.
 *
 * Ведётся и по удавшимся: без них не видно, что у автора вообще были архивы, и
 * «ни одного нераспакованного» не отличить от «ни одного архива».
 *
 * @param postKey `сайт:сервис:идПоста` — тот же ключ, что у записи о выгрузке.
 * @param candidates сколько паролей перебрали. Ноль — пароль взять было неоткуда.
 * @param unpackRevision поколение разбора, при котором получен исход.
 */
@Entity(
    tableName = "post_archives",
    primaryKeys = ["postKey", "archiveName"],
    indices = [Index(value = ["unpacked"])],
)
internal data class PostArchiveEntity(
    val postKey: String,
    val archiveName: String,
    val creatorName: String,
    val postId: String,
    val postTitle: String,
    val unpacked: Boolean,
    val candidates: Int,
    val unpackRevision: Int,
    val recordedAtMs: Long,

    /** Сколько файлов вышло из архива. 0 — запись сделана до того, как их считали. */
    val entryCount: Int = 0,
)
