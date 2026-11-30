package su.afk.kemonos.storage.entity.pikpak.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import su.afk.kemonos.storage.entity.pikpak.PikPakIndexEntity

@Dao
internal interface PikPakIndexDao {

    @Query("SELECT * FROM pikpak_index WHERE remotePath = :remotePath AND deletedAtMs IS NULL")
    suspend fun contents(remotePath: String): List<PikPakIndexEntity>

    @Query(
        """
        SELECT * FROM pikpak_index
        WHERE remotePath = :remotePath AND fileName = :fileName AND deletedAtMs IS NULL
        """
    )
    suspend fun file(remotePath: String, fileName: String): PikPakIndexEntity?

    @Query("SELECT COUNT(*) FROM pikpak_index WHERE remotePath = :remotePath AND deletedAtMs IS NULL")
    suspend fun count(remotePath: String): Int

    /**
     * Архивы, лежащие в папке автора нераспакованными.
     *
     * Распакованный архив в облако не едет — уезжает только его содержимое, —
     * так что каждый оставшийся `.zip` и есть тот, к которому не подобрался
     * пароль. Считать их по именам куда надёжнее, чем гадать по логам.
     */
    @Query(
        """
        SELECT fileName FROM pikpak_index
        WHERE remotePath = :remotePath
          AND deletedAtMs IS NULL
          AND kind <> :folderKind
          AND LOWER(fileName) LIKE '%.zip'
        ORDER BY fileName
        """
    )
    suspend fun packedArchiveNames(remotePath: String, folderKind: String): List<String>

    /** То же, но для одного поста и с идентификаторами: по ним файл и качают. */
    @Query(
        """
        SELECT * FROM pikpak_index
        WHERE remotePath = :remotePath
          AND deletedAtMs IS NULL
          AND kind <> :folderKind
          AND fileName LIKE :prefix || '%' ESCAPE '\'
          AND LOWER(fileName) LIKE '%.zip'
        ORDER BY fileName
        """
    )
    suspend fun packedArchivesWithPrefix(
        remotePath: String,
        prefix: String,
        folderKind: String,
    ): List<PikPakIndexEntity>

    @Query("SELECT MAX(verifiedAtMs) FROM pikpak_index WHERE remotePath = :remotePath")
    suspend fun verifiedAtMs(remotePath: String): Long?

    @Query(
        """
        SELECT COUNT(*) FROM pikpak_index
        WHERE remotePath = :remotePath AND deletedAtMs IS NULL
          AND fileName LIKE :prefix || '%' ESCAPE '\'
        """
    )
    suspend fun countWithPrefix(remotePath: String, prefix: String): Int

    /**
     * Имена файлов поста — и в самой папке автора, и в распакованных архивах.
     *
     * Файлы поста нумеруются сквозняком, но лежат в разных местах: что было
     * внутри архива, уезжает в подпапку. Считая только верхний уровень, в
     * нумерации видишь дыры там, где их нет, и пост с архивом никогда не
     * признаётся выгруженным — сколько бы раз его ни качали.
     *
     * Папки исключены: у имени папки архива на конце свой номер, к нумерации
     * файлов отношения не имеющий. Незавершённые записи тоже: имя они
     * занимают, а файлом ещё не стали.
     */
    @Query(
        """
        SELECT fileName FROM pikpak_index
        WHERE deletedAtMs IS NULL
          AND fileName LIKE :prefix || '%' ESCAPE '\'
          AND kind <> :folderKind
          AND (phase IS NULL OR phase = :completePhase)
          AND (
            remotePath = :remotePath
            OR remotePath LIKE :remotePath || '/' || :prefix || '%' ESCAPE '\'
          )
        ORDER BY fileName
        """
    )
    suspend fun namesWithPrefix(
        remotePath: String,
        prefix: String,
        folderKind: String,
        completePhase: String,
    ): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<PikPakIndexEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: PikPakIndexEntity)

    /** Один файл убрали из папки — слепок обязан узнать об этом сразу. */
    @Query(
        """
        UPDATE pikpak_index SET deletedAtMs = :nowMs
        WHERE remotePath = :remotePath AND fileName = :fileName AND deletedAtMs IS NULL
        """
    )
    suspend fun markMissing(remotePath: String, fileName: String, nowMs: Long)

    /** Файл пропал из папки. Строка остаётся: она и есть запись о пропаже. */
    @Query("UPDATE pikpak_index SET deletedAtMs = :nowMs WHERE remotePath = :remotePath AND deletedAtMs IS NULL")
    suspend fun markAllMissing(remotePath: String, nowMs: Long)

    /**
     * Заменяет слепок папки ответом сервера.
     *
     * Сначала вся папка помечается пропавшей, затем пришедшие файлы кладутся
     * поверх с чистой пометкой. Так не нужно перечислять тысячи имён в SQL —
     * у SQLite предел на число параметров запроса — и пропавшим остаётся ровно
     * то, чего в ответе не было.
     */
    @Transaction
    suspend fun replace(remotePath: String, items: List<PikPakIndexEntity>, nowMs: Long) {
        markAllMissing(remotePath, nowMs)
        if (items.isNotEmpty()) upsert(items)
    }

    @Query("DELETE FROM pikpak_index WHERE remotePath = :remotePath")
    suspend fun forget(remotePath: String)
}
