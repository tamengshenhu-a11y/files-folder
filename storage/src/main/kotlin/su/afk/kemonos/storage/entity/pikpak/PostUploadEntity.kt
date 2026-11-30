package su.afk.kemonos.storage.entity.pikpak

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Пост, который приложение довело до облака целиком.
 *
 * Запись о собственном действии, а не слепок чужой папки. Раньше «этот пост
 * уже выгружен» выводилось из имён файлов в облаке: номер поста в ленте, дата
 * и заголовок складывались в префикс, и в папке считались совпадения. Любое
 * смещение — удалённый старый пост сдвигает нумерацию, автор правит заголовок —
 * ломало совпадение, и автор скачивался заново целиком.
 *
 * @param id `сайт:сервис:идПоста` — тот же ключ, что у записи о неудаче.
 * @param creatorKey `сайт:сервис:автор`, чтобы можно было забыть автора целиком.
 */
@Entity(
    tableName = "post_uploads",
    indices = [Index(value = ["creatorKey"])],
)
internal data class PostUploadEntity(
    @PrimaryKey val id: String,
    val creatorKey: String,
    val postId: String,
    val fileCount: Int,
    val uploadedAtMs: Long,
)
