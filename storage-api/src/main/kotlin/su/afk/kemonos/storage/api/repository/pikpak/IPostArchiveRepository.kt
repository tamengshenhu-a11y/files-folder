package su.afk.kemonos.storage.api.repository.pikpak

import kotlinx.coroutines.flow.Flow

/**
 * Исход распаковки одного архива.
 *
 * @param candidates сколько паролей перебрали. Ноль значит не «пароль не тот»,
 *        а «пароль негде было взять» — это разные поломки.
 */
data class PostArchive(
    val postKey: String,
    val archiveName: String,
    val creatorName: String,
    val postId: String,
    val postTitle: String,
    val unpacked: Boolean,
    val candidates: Int,
    val unpackRevision: Int,
    val recordedAtMs: Long,

    /**
     * Сколько файлов вышло из архива. 0 — разбор был до того, как их считали.
     *
     * По нему видно, доехало ли содержимое: пока в облачной папке не лежат все
     * до одного, сам архив оттуда убирать нельзя — заново его взять негде.
     */
    val entryCount: Int = 0,
)

/**
 * История распаковки архивов.
 *
 * Пост с архивом, к которому не подобрался пароль, всё равно считается
 * выгруженным — архив уезжает в облако как есть. Без этой записи он навсегда
 * таким и оставался бы: следующий обход его пропускает, и никакая правка
 * подбора пароля до него уже не доходит.
 */
interface IPostArchiveRepository {

    /** Архивы, оставшиеся запакованными, — новые сверху. */
    fun observePacked(): Flow<List<PostArchive>>

    /** Стоит ли взять пост заново: разбор поумнел с тех пор, как его пробовали. */
    suspend fun needsAnotherTry(postKey: String, revision: Int): Boolean

    /** Всё, что записано про архивы одного поста. */
    suspend fun ofPost(postKey: String): List<PostArchive>

    suspend fun packedCount(): Int

    suspend fun record(items: List<PostArchive>)

    suspend fun forgetPost(postKey: String)

    suspend fun clear()
}
