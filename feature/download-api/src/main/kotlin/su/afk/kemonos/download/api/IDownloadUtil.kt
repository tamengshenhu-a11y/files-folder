package su.afk.kemonos.download.api

interface IDownloadUtil {
    /**
     * @return id задачи в DownloadManager (можно использовать для трекинга/проверки)
     */
    /**
     * @param postIndex порядковый номер поста в ленте автора, начиная с 1.
     *                  null — пост скачивают поштучно, места в ленте не знаем.
     * @param postPublished дата публикации: попадает в имя файла.
     * @param fileIndex порядковый номер файла внутри поста, начиная с 1.
     */
    suspend fun enqueueSystemDownload(
        url: String,
        fileName: String?,
        service: String? = null,
        creatorName: String? = null,
        postId: String? = null,
        postTitle: String? = null,
        postIndex: Int? = null,
        postPublished: String? = null,
        fileIndex: Int = 1,

        /**
         * Готовое имя файла вместо сборки по схеме.
         *
         * Нужно перезапуску: номера поста и файла в записи о загрузке не
         * хранятся, а пересобранное имя отличалось бы от уже скачанного.
         */
        overrideName: String? = null,
    ): Long

    /**
     * Файл с тем же именем уже лежит в папке загрузки и не пустой.
     *
     * Повторная постановка тогда не нужна: системный загрузчик скачал бы его ещё раз.
     */
    suspend fun isAlreadyOnDisk(
        url: String,
        fileName: String?,
        service: String? = null,
        creatorName: String? = null,
        postId: String? = null,
        postTitle: String? = null,
        postIndex: Int? = null,
        postPublished: String? = null,
        fileIndex: Int = 1,
        overrideName: String? = null,
    ): Boolean

    /**
     * Придерживает массовую постановку загрузок.
     *
     * Системный загрузчик качает сам и сколько захочет, поэтому единственный
     * способ соблюсти просьбу держателя файловых серверов — не отдавать ему
     * больше, чем он должен вести одновременно, и не чаще, чем раз в секунду.
     *
     * Поштучная загрузка по нажатию этого не ждёт: просьба про поток, а не про
     * один файл.
     */
    suspend fun awaitDownloadSlot()

    /**
     * Файл из пачки — «все файлы поста» и подобное: уходит загрузчику, когда
     * у него освободится место, с тем же соблюдением просьбы держателя
     * серверов, что и [awaitDownloadSlot]. До тех пор ждёт в списке загрузок,
     * в том числе после закрытия приложения.
     *
     * Сразу не возвращает номер загрузки: его ещё нет.
     */
    suspend fun enqueueWhenAllowed(
        url: String,
        fileName: String?,
        service: String? = null,
        creatorName: String? = null,
        postId: String? = null,
        postTitle: String? = null,
        postIndex: Int? = null,
        postPublished: String? = null,
        fileIndex: Int = 1,
        overrideName: String? = null,
    ) {
        awaitDownloadSlot()
        enqueueSystemDownload(url, fileName, service, creatorName, postId, postTitle, postIndex, postPublished, fileIndex, overrideName)
    }

    /** Есть ли место у загрузчика прямо сейчас. */
    suspend fun hasRoomNow(): Boolean = true

    /** [awaitDownloadSlot] перед [enqueueQueueDownload]: для файлов очереди в воркере с уведомлением. */
    suspend fun awaitQueueSlot() = awaitDownloadSlot()

    /**
     * The same for one file: a pause one server asked for ("429", "503")
     * holds only files from that server. Google Drive files do not wait for
     * Pawchive, nor Pawchive files for Google.
     */
    suspend fun awaitQueueSlot(url: String) = awaitQueueSlot()

    /** How long the server of [url] asked to be left alone still, in ms; 0 when it did not. */
    fun serverPauseLeftMs(url: String?): Long = 0L

    /**
     * Файл очереди, которая идёт в воркере с уведомлением, — после
     * [awaitDownloadSlot].
     *
     * Если приложение умеет ([IDownloadStaging.transfersInProcess]), файл
     * качает оно само, в этом процессе: системный загрузчик в фоне держит
     * квота заданий. Иначе — системный, как [enqueueSystemDownload].
     *
     * @param overrideName готовое имя вместо сборки по схеме; может быть путём
     * внутри папки поста (`папка/вложенная/имя.ext`) — так ложится содержимое
     * папки Google Drive.
     * @return номер загрузки — его понимают те же списки и [IDownloadRows].
     */
    suspend fun enqueueQueueDownload(
        url: String,
        fileName: String?,
        service: String? = null,
        creatorName: String? = null,
        postId: String? = null,
        postTitle: String? = null,
        postIndex: Int? = null,
        postPublished: String? = null,
        fileIndex: Int = 1,
        overrideName: String? = null,
    ): Long = enqueueSystemDownload(url, fileName, service, creatorName, postId, postTitle, postIndex, postPublished, fileIndex, overrideName)

    /**
     * Ссылки этого вида качает только загрузчик приложения
     * ([IDownloadSourceResolver]): в этой сборке их можно ставить.
     */
    fun canFetchInApp(url: String): Boolean = false

    /**
     * Продолжает загрузки [enqueueQueueDownload], которые оборвала смерть
     * процесса (обновление приложения, система), с того места, где они встали.
     * Системные продолжает сам системный загрузчик — их это не касается.
     *
     * @return сколько продолжено.
     */
    suspend fun resumeInterrupted(ids: Collection<Long>): Int = 0

    /**
     * Every download of the app's own downloader that the last process left
     * unfinished, the ones no queue carries too (single downloads, restarts).
     */
    suspend fun resumeAllInterrupted(): Int = 0

    /** Whether a download of the app's own downloader is under way (or waiting for the network). */
    fun appDownloadsRunning(): Boolean = false
}
