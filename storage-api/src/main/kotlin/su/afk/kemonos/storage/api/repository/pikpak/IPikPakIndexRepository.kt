package su.afk.kemonos.storage.api.repository.pikpak

/**
 * Файл, который сервер подтвердил как лежащий в папке.
 *
 * @param deletedAtMs когда файл пропал из папки; null — он там и сейчас.
 *        Запись о пропаже не удаляется: по ней следующая массовая загрузка
 *        понимает, что файл надо залить заново, а не считать его на месте.
 */
data class PikPakIndexedFile(
    val remotePath: String,
    val fileName: String,
    val fileId: String?,
    val sizeBytes: Long,

    /** Папка или файл: в списке папки автора встречается и то и другое. */
    val kind: String?,

    /**
     * Состояние файла на стороне PikPak.
     *
     * Незавершённая запись занимает имя, но файлом ещё не является — без этого
     * поля восстановленный из базы слепок принимал бы её за готовый файл.
     */
    val phase: String?,
    val verifiedAtMs: Long,
    val deletedAtMs: Long? = null,
)

/**
 * Слепок содержимого папок PikPak, переживающий перезапуск.
 *
 * Без него список файлов автора жил только в памяти процесса: после каждого
 * запуска приложение перечитывало папку целиком — для автора с пятнадцатью
 * тысячами файлов это полторы сотни запросов подряд.
 */
interface IPikPakIndexRepository {

    /** Актуальное содержимое папки: без записей о пропавших файлах. */
    suspend fun contents(remotePath: String): List<PikPakIndexedFile>

    /** Сколько файлов числится за папкой. Считает база: разворачивать её в память незачем. */
    suspend fun count(remotePath: String): Int

    /** Архивы одного поста, оставшиеся запакованными, — с идентификаторами. */
    suspend fun packedArchivesWithPrefix(remotePath: String, prefix: String): List<PikPakIndexedFile>

    /** Имена архивов, оставшихся в папке нераспакованными. */
    suspend fun packedArchiveNames(remotePath: String): List<String>

    /** Когда папку в последний раз сверяли с сервером. null — никогда. */
    suspend fun verifiedAtMs(remotePath: String): Long?

    /**
     * Заменяет слепок папки тем, что вернул сервер.
     *
     * Файлы, которых в ответе нет, помечаются пропавшими, а не удаляются.
     */
    suspend fun replace(remotePath: String, files: List<PikPakIndexedFile>, nowMs: Long)

    /** Добавляет один файл сразу после загрузки, не перечитывая папку. */
    suspend fun remember(file: PikPakIndexedFile)

    /** Один файл папки по имени. null — в слепке его нет. */
    suspend fun file(remotePath: String, fileName: String): PikPakIndexedFile?

    /** Сколько файлов папки начинается с этой строки: проверка «пост уже залит». */
    suspend fun countWithPrefix(remotePath: String, prefix: String): Int

    /** Имена файлов папки с этим префиксом — для проверки нумерации поста. */
    suspend fun namesWithPrefix(remotePath: String, prefix: String): List<String>

    /** Отмечает один файл пропавшим: его убрали из папки. */
    suspend fun markMissing(remotePath: String, fileName: String)

    suspend fun forget(remotePath: String)
}
