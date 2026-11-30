package su.afk.kemonos.storage.api.repository.pikpak

/**
 * Одна единица работы конвейера «скачать локально → загрузить в PikPak».
 *
 * Запись живёт дольше процесса: воркер поднимается заново после перезапуска
 * приложения и продолжает с той стадии, на которой остановился.
 */
data class PikPakTransfer(
    /** Стабильный ключ: "{site}:{service}:{postId}:{sha1(url)}". */
    val id: String,

    /** Прямая ссылка на файл у источника (pawchive и т.п.). */
    val sourceUrl: String,

    val fileName: String,

    /** Папка внутри PikPak: "Kemonos/<creator>/<post>". */
    val remotePath: String,

    val site: String?,
    val service: String?,
    val creatorName: String?,
    val postId: String?,
    val postTitle: String?,

    val status: PikPakTransferStatus,

    /** Локальная копия: content:// (MediaStore) или file:// (кэш). */
    val localUri: String? = null,

    /** Размер файла: известен после локального скачивания. */
    val sizeBytes: Long = -1L,

    /** Сколько байт уже прошло текущую стадию. */
    val progressBytes: Long = 0L,

    /** GCID (хэш Xunlei), по которому PikPak умеет «мгновенную» загрузку. */
    val gcid: String? = null,

    /** id файла в PikPak после успешной загрузки. */
    val remoteFileId: String? = null,

    /** Файл уже лежал в PikPak — байты не передавались. */
    val instantUpload: Boolean = false,

    val errorMessage: String? = null,
    val attempt: Int = 0,

    val createdAtMs: Long,
    val updatedAtMs: Long,
)

enum class PikPakTransferStatus {
    /** В очереди, воркер ещё не начал. */
    QUEUED,

    /** Идёт скачивание с источника на устройство. */
    DOWNLOADING,

    /** Локальная копия готова, ждём стадию загрузки. */
    DOWNLOADED,

    /** Идёт отдача байтов в хранилище PikPak. */
    UPLOADING,

    DONE,

    FAILED,

    /** Отменён пользователем. */
    CANCELED;

    val isTerminal: Boolean get() = this == DONE || this == FAILED || this == CANCELED

    val isRunning: Boolean get() = this == DOWNLOADING || this == UPLOADING
}
