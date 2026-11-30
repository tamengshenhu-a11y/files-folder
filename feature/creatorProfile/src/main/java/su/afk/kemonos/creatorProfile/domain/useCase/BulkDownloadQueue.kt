package su.afk.kemonos.creatorProfile.domain.useCase

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.creatorProfile.data.sync.CreatorSyncStore
import su.afk.kemonos.creatorProfile.domain.sync.CreatorSyncRecord
import su.afk.kemonos.creatorProfile.work.BulkQueueWorker
import su.afk.kemonos.pikpak.api.BulkDownloadEntry
import su.afk.kemonos.pikpak.api.BulkDownloadPhase
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.storage.api.repository.pikpak.BulkQueueItem
import su.afk.kemonos.storage.api.repository.pikpak.IBulkQueueRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Очередь массовых загрузок.
 *
 * Живёт в базе, а не в памяти: система убивает процесс при первой возможности,
 * и заявки пропадали вместе с ним. Разбирает очередь [BulkQueueWorker] —
 * обычной корутине система не даёт работать, пока приложение свёрнуто.
 */
@Singleton
internal class BulkDownloadQueue @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val downloadCreatorPosts: DownloadCreatorPostsUseCase,
    private val progress: IBulkDownloadProgress,
    private val enqueuer: IPikPakTransferEnqueuer,
    private val syncStore: CreatorSyncStore,
    private val queue: IBulkQueueRepository,
) : IBulkDownloadQueue {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Автор, которым очередь занята прямо сейчас, и его задача.
     *
     * Держится, чтобы снятие заявки могло оборвать именно его: убрать строку
     * из базы мало — разбор очереди в этот момент сидит внутри работы над ним
     * и ждёт её конца, а ждать там можно часами.
     */
    @Volatile
    private var activeRun: Pair<String, Job>? = null

    override val entries: StateFlow<List<BulkDownloadEntry>> = queue.observeAll()
        .map { items -> items.map(::toEntry) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * Постановка синхронная: экран должен сразу узнать, добавился автор или
     * уже стоял в очереди, чтобы показать нужное сообщение.
     */
    override fun reserve(entry: BulkDownloadEntry, zipFlat: Boolean): Boolean {
        val added = runBlocking {
            queue.add(
                BulkQueueItem(
                    key = entry.key,
                    service = entry.service,
                    creatorId = entry.creatorId,
                    creatorName = entry.creatorName,
                    zipFlat = zipFlat,
                    createdAtMs = System.currentTimeMillis(),
                    tags = entry.tags,
                )
            )
        }

        if (!added) return false

        resume()
        return true
    }

    override fun cancel(key: String) {
        scope.launch { queue.remove(key) }

        /**
         * Снятый автор перестаёт быть текущим сразу.
         *
         * Уже поставленные воркеры это не трогает — их работа доедет до конца,
         * как и сказано в вопросе при снятии, — но очередь идёт дальше, а не
         * стоит на авторе, которого в ней больше нет.
         */
        activeRun?.takeIf { (activeKey, _) -> activeKey == key }?.second?.cancel()
    }

    override fun clear() {
        scope.launch { queue.clear() }
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    /**
     * Возобновляет разбор очереди.
     *
     * Вызывается и при постановке, и при запуске приложения: работа могла быть
     * убита вместе с процессом, а заявки в базе остались.
     */
    override fun resume() {
        /** KEEP: работающий разборщик сам подберёт новую заявку из базы. */
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BulkQueueWorker>().build(),
        )
    }

    /**
     * Забирает авторов по одному, пока очередь не опустеет.
     *
     * @param onCreatorStarted вызывается перед каждым автором: воркеру нужно
     *        обновить уведомление, иначе процесс замёрзнет между авторами.
     *        Вторым аргументом — сколько авторов ещё ждёт.
     */
    suspend fun drain(onCreatorStarted: suspend (creatorName: String, waiting: Int) -> Unit) {
        while (true) {
            val pending = queue.all()
            val item = pending.firstOrNull() ?: break

            runCatching { enqueuer.setZipFlat(item.zipFlat) }
            onCreatorStarted(item.creatorName, pending.size - 1)

            runCreator(item)

            /** Готовый автор уходит из очереди в любом случае: иначе она встанет на нём. */
            queue.remove(item.key)
        }

        sweepDrafts()
    }

    /**
     * Один автор — одна задача, которую можно снять отдельно от очереди.
     *
     * Отмену наружу не глушим: снятый разборщик обязан остановиться, а не
     * взяться за следующего автора. Обрыв же одной задачи отмены не даёт —
     * [Job.cancel] на потомке родителя не трогает, — и очередь просто идёт
     * дальше.
     */
    private suspend fun runCreator(item: BulkQueueItem): Unit = coroutineScope {
        val work = launch {
            try {
                run(item)
            } catch (e: CancellationException) {
                android.util.Log.i("KemonosBulk", "queue entry dropped ${item.key}")
                throw e
            } catch (e: Throwable) {
                android.util.Log.w("KemonosBulk", "queue entry failed", e)
            }
        }

        activeRun = item.key to work

        try {
            work.join()
        } finally {
            activeRun = null
        }
    }

    private suspend fun run(item: BulkQueueItem) = try {
        android.util.Log.i("KemonosBulk", "queue start ${item.key}")

        /**
         * Полоса поднимается раньше всякого счёта.
         *
         * Сверка с облаком и чтение ленты занимают у крупного автора минуты, а
         * файлов на этот момент ещё не сосчитано. Полоса вставала только после
         * них, и всё это время загрузка выглядела оборвавшейся.
         */
        progress.begin(item.creatorName, BulkDownloadPhase.CHECKING_CLOUD)

        prepareAndRun(item)
    } finally {
        /**
         * Автор отработан — полосу снимаем здесь, а не по счётчику файлов.
         *
         * В finally, потому что снятая или сорвавшаяся загрузка тоже обязана
         * её убрать: иначе полоса висит до следующего запуска приложения.
         */
        progress.finish()
    }

    private suspend fun prepareAndRun(item: BulkQueueItem) {
        warnIfCloudNearlyFull()

        /**
         * Брошенные черновики убираются перед каждым автором.
         *
         * Раньше их убирали только при запуске приложения и когда работы не
         * оставалось вовсе. Приложение же живёт сутками, а работа не кончается,
         * и папки остановленных воркеров копились до предела кэша — после чего
         * подготовка вставала намертво, потому что уборка ждала конца работы,
         * а работа ждала уборки.
         */
        runCatching { enqueuer.clearStaleDrafts() }
            .onFailure { android.util.Log.w("KemonosBulk", "draft sweep failed", it) }

        /**
         * Папка автора сверяется до обхода ленты.
         *
         * Проверка «пост уже в облаке» читает только местный слепок папки, а
         * тот заполняется лишь попутно — при выгрузке. Автору, выгруженному
         * прошлой версией или с другого устройства, слепка не досталось, и
         * лента качалась заново целиком, хотя в облаке уже всё лежало.
         */
        runCatching { enqueuer.syncCloudIndex(item.creatorName) }

        val result = downloadCreatorPosts(
            service = item.service,
            creatorId = item.creatorId,
            creatorName = item.creatorName,
            tags = item.tags,
        )

        awaitCompletion(item.creatorName)

        syncStore.remember(
            CreatorSyncRecord(
                key = item.key,
                service = item.service,
                creatorId = item.creatorId,
                creatorName = item.creatorName,
                newestPostId = result.newestPostId,
                uploadedAtMs = System.currentTimeMillis(),
            )
        )

        android.util.Log.i(
            "KemonosBulk",
            "queue done ${item.key} posts=${result.posts} files=${result.files}",
        )
    }

    /**
     * Предупреждает, когда в облаке почти не осталось места.
     *
     * Загрузку не останавливает: сколько именно займёт автор, заранее не
     * известно, а обрывать работу по догадке хуже, чем предупредить.
     */
    private suspend fun warnIfCloudNearlyFull() {
        val free = runCatching { enqueuer.freeBytes() }.getOrNull() ?: return

        if (free < LOW_SPACE_BYTES) {
            android.util.Log.w(
                "KemonosBulk",
                "PikPak has only ${free / 1024 / 1024} MB left before this creator",
            )
        }
    }

    /**
     * Ждёт, пока автор действительно уедет в облако.
     *
     * Считается по самой работе, а не по полосе прогресса: её двигают все
     * воркеры сразу, включая доедающих предыдущего автора.
     */
    private suspend fun awaitCompletion(creatorName: String?) = coroutineScope {
        /**
         * Пока идёт разбор архивов, полоса говорит именно это.
         *
         * У автора, целиком уехавшего в облако, обход ленты — сплошные
         * пропуски и заканчивается за секунды: полоса добегает до ста
         * процентов сразу, а работа только начинается. Всё время разбора она
         * так и стояла на ста процентах, будто зависла.
         */
        val phaseLabel = launch {
            enqueuer.observeUnpackingCount().collect { archives ->
                if (archives > 0) {
                    progress.unpacking(creatorName.orEmpty(), archives)
                } else {
                    /** Архивы разобраны — остаётся обычная выгрузка, с её счётом. */
                    progress.begin(creatorName.orEmpty(), BulkDownloadPhase.TRANSFERRING)
                }
            }
        }

        val finished = withTimeoutOrNull(RUN_TIMEOUT_MS) { awaitWorkDrained() }
        phaseLabel.cancel()

        if (finished == null) android.util.Log.w("KemonosBulk", "queue entry timed out, moving on")
    }

    /**
     * Ноль незавершённых работ, подтверждённый паузой.
     *
     * Между постами счётчики на мгновение падают до нуля: воркер следующего
     * файла ещё не успел взять его в работу.
     */
    private suspend fun awaitWorkDrained() {
        while (true) {
            combine(
                enqueuer.observePreparingCount(),
                enqueuer.observeActiveCount(),
            ) { preparing, transfers -> preparing + transfers }
                .first { it == 0 }

            delay(SETTLE_MS)

            val still = enqueuer.observePreparingCount().first() + enqueuer.observeActiveCount().first()
            if (still == 0) return
        }
    }

    /**
     * Убирает черновики, когда работы не осталось.
     *
     * Здесь это безопасно: очередь пуста, а каждый автор снят с неё только
     * после того, как его файлы доехали в облако.
     */
    private suspend fun sweepDrafts() {
        android.util.Log.i("KemonosBulk", "queue idle, clearing drafts")
        runCatching { enqueuer.clearDrafts() }
    }

    private fun toEntry(item: BulkQueueItem) = BulkDownloadEntry(
        key = item.key,
        service = item.service,
        creatorId = item.creatorId,
        creatorName = item.creatorName,
        tags = item.tags,
    )

    private companion object {
        const val WORK_NAME = "bulk-download-queue"
        const val RUN_TIMEOUT_MS = 6L * 60 * 60 * 1_000
        const val SETTLE_MS = 3_000L
        const val LOW_SPACE_BYTES = 5L * 1024 * 1024 * 1024
    }
}
