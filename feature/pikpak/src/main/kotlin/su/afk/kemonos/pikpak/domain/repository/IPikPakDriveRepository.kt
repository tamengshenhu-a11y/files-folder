package su.afk.kemonos.pikpak.domain.repository

import su.afk.kemonos.pikpak.data.oss.OssCredentials

/** Что ответил PikPak на попытку создать файл. */
internal sealed interface PikPakCreateFileResult {

    /** Файл с таким хэшем уже есть на серверах — байты передавать не нужно. */
    data class Instant(val fileId: String?) : PikPakCreateFileResult

    /** Выданы креды бакета: файл надо отдать самостоятельно. */
    data class Resumable(
        val fileId: String?,
        val credentials: OssCredentials,
    ) : PikPakCreateFileResult
}

/** Запись в папке, оставшаяся без содержимого. */
internal data class PikPakUnfinishedFile(
    val id: String,
    val name: String,
)

/** Архив, оставшийся в облаке запакованным. */
internal data class PikPakPackedArchive(
    val id: String,
    val name: String,
)

/** Файл, который уже лежит в целевой папке. */
internal data class PikPakExistingFile(
    val id: String?,
    val sizeBytes: Long?,
)

internal interface IPikPakDriveRepository {

    /**
     * Создаёт недостающие папки пути и возвращает id последней.
     *
     * @param path сегменты вида "Kemonos/pawchive/Автор"; пустой путь = корень диска.
     */
    suspend fun ensureFolderPath(path: String): String

    /**
     * id папки пути, если она уже существует. Ничего не создаёт.
     *
     * Нужна проверке дублей: ради вопроса «файл уже там?» плодить пустые папки
     * на чужом диске не стоит.
     */
    suspend fun findFolderPath(path: String): String?

    /**
     * Вычитывает папку автора в слепок, если его там ещё нет.
     *
     * [namesWithPrefix] спрашивает только базу и на пустой ответ сказать
     * ничего не может: «поста в папке нет» и «про папку ничего не известно»
     * выглядят для неё одинаково. Второе означало, что автор, давно уехавший
     * в облако, скачивался заново целиком. Одна сверка перед обходом ленты
     * делает ответ базы осмысленным; запросы идут к облаку, а не к источнику,
     * и его просьбы не задевают.
     *
     * @return сколько файлов известно про папку. 0 — папки в облаке нет.
     */
    suspend fun ensureFolderIndexed(remotePath: String): Int

    /**
     * Ссылка на скачивание файла, уже лежащего в облаке.
     *
     * Живёт недолго, поэтому берётся непосредственно перед скачиванием.
     */
    suspend fun downloadLink(fileId: String): String?

    /** Архивы одного поста, оставшиеся в его папке запакованными. */
    suspend fun packedArchivesOfPost(remotePath: String, prefix: String): List<PikPakPackedArchive>

    /**
     * Архивы, лежащие в папке автора нераспакованными.
     *
     * Распакованный архив в облако не едет — уезжает только его содержимое.
     * Значит каждый оставшийся `.zip` — это тот, к которому не подобрался
     * пароль, и число их прямо отвечает на вопрос «распаковка работает?».
     */
    suspend fun packedArchiveNames(remotePath: String): List<String>

    /**
     * Заранее известная часть имён файлов поста уже есть в папке.
     *
     * Имя целиком собирается только после скачивания — номер файла зависит от
     * содержимого архивов, — но начало известно заранее. По нему пост, который
     * уже уехал в облако, пропускается целиком, не тратя трафик.
     *
     * @return имена найденных файлов, отсортированные.
     */
    suspend fun namesWithPrefix(remotePath: String, prefix: String): List<String>

    /**
     * Файл с таким именем в папке, если он там уже есть.
     *
     * Проверяется до скачивания: раз файл на месте, качать его на устройство
     * ради вычисления хэша незачем.
     */
    suspend fun findFile(parentId: String, name: String): PikPakExistingFile?

    /** Имена вложенных папок: по ним видно, каких авторов уже выгружали. */
    suspend fun childFolderNames(parentId: String): Set<String>

    /**
     * Записи, которые сервер завёл, но файлами так и не сделал.
     *
     * Именно они выглядят как «загружено» в очереди и как пустое место в облаке.
     */
    suspend fun unfinishedFiles(parentId: String): List<PikPakUnfinishedFile>

    /**
     * Убирает один файл и вычёркивает его из слепка.
     *
     * Слепок правится сразу: иначе следующий заход снова нашёл бы этот архив
     * запакованным и пошёл качать то, чего уже нет.
     */
    suspend fun trashFile(remotePath: String, fileName: String, fileId: String)

    /** Убирает записи в корзину и забывает содержимое папки. */
    suspend fun trash(parentId: String, ids: List<String>)

    suspend fun createFile(
        name: String,
        size: Long,
        gcid: String,
        parentId: String,
    ): PikPakCreateFileResult

    /** Занятое и доступное место, байты. null = сервер не сообщил. */
    suspend fun quota(): Pair<Long, Long>?
}
