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
}
