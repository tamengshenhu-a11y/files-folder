package su.afk.kemonos.storage.api.repository.pikpak

import kotlinx.coroutines.flow.Flow

interface IPikPakTransfersRepository {

    /**
     * Вся очередь целиком.
     *
     * Строк в ней сотни тысяч: брать её ради счётчика или пары строк нельзя —
     * список пересобирается на каждое изменение в базе, а во время загрузки
     * они идут непрерывно.
     */
    fun observeAll(): Flow<List<PikPakTransfer>>

    /** Последние задачи — для экрана, которому весь список и не нужен. */
    fun observeRecent(limit: Int): Flow<List<PikPakTransfer>>

    /** Сколько задач ещё в работе. Считает база, а не приложение. */
    fun observeActiveCount(): Flow<Int>

    /** Сколько задач в каждом состоянии: экрану хватает этого, чтобы решить, что показывать. */
    fun observeStatusCounts(): Flow<Map<PikPakTransferStatus, Int>>

    suspend fun get(id: String): PikPakTransfer?

    /**
     * @return true, если записи ещё не было. Повторная постановка того же файла
     *         не создаёт дубль и не сбрасывает уже сделанную работу.
     */
    suspend fun enqueue(item: PikPakTransfer): Boolean

    suspend fun update(item: PikPakTransfer)

    suspend fun updateStatus(
        id: String,
        status: PikPakTransferStatus,
        errorMessage: String? = null,
    )

    suspend fun updateProgress(id: String, progressBytes: Long, sizeBytes: Long)

    /** Незавершённые задачи: для перепланирования после старта процесса. */
    suspend fun byStatus(statuses: Set<PikPakTransferStatus>): List<PikPakTransfer>

    suspend fun pending(): List<PikPakTransfer>

    /**
     * Сколько файлов поста ещё могут понадобиться: незавершённые и провалившиеся.
     *
     * Именно счётчик, а не список: таблица переносов разрослась до сотен тысяч
     * строк, и выгружать её целиком после каждого файла — верный способ
     * исчерпать память процесса.
     */
    suspend fun retryableCountForPost(postId: String): Int

    /**
     * Все ли файлы поста доехали до облака.
     *
     * false и когда пост пуст: записывать в выгруженные нечего.
     */
    suspend fun isPostFullyUploaded(postId: String): Boolean

    suspend fun delete(id: String)

    suspend fun deleteByStatus(statuses: Set<PikPakTransferStatus>)
}
