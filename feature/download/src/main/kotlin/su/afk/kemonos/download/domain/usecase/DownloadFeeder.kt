package su.afk.kemonos.download.domain.usecase

import android.app.DownloadManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import su.afk.kemonos.utils.DispatcherProvider
import javax.inject.Inject
import javax.inject.Singleton

/** Метка записи, которая ждёт места у загрузчика: перезапуск или файл, поставленный пачкой. */
internal const val WAITING_LABEL = "WAITING_FOR_SLOT"

/**
 * Отдаёт загрузчику ждущие записи по мере того, как у него освобождаются места.
 *
 * Пачки — «Перезапустить все», «все файлы поста» — прежде уходили загрузчику
 * разом. На эмуляторе десять перезапусков дали одиннадцать одновременных
 * загрузок и три запроса в секунду, а держатель файловых серверов просил о
 * пяти и об одном. Теперь запись помечается ждущей ([WAITING_LABEL]) и видна в
 * списке как «В очереди», а отдаёт её загрузчику этот раздатчик — через то же
 * ожидание места, что и у массовой загрузки ([IDownloadUtil.awaitDownloadSlot]).
 *
 * Зовут его сразу после пометки, по окончании каждой загрузки (тогда и
 * освобождается место), при открытии списка и после обновления приложения.
 * Метка лежит на диске: ждущие переживают и закрытие приложения, и его
 * обновление.
 */
@Singleton
internal class DownloadFeeder @Inject constructor(
    private val tracked: ITrackedDownloadsRepository,
    private val restart: RestartDownloadUseCase,
    private val downloads: IDownloadUtil,
    dispatchers: DispatcherProvider,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)

    /** Раздаёт один за раз: второй вызов, пока идёт первый, ничего не делает — первый увидит и новых. */
    private val feeding = Mutex()

    /** Ставит записи в очередь на перезапуск — в том порядке, в каком они даны. */
    suspend fun restartLater(items: Collection<TrackedDownload>) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        items.forEachIndexed { index, item ->
            tracked.updateRuntimeState(
                downloadId = item.downloadId,
                lastStatus = DownloadManager.STATUS_PENDING,
                lastReason = null,
                lastErrorLabel = WAITING_LABEL,
                lastSeenAtMs = now + index,
            )
        }
        kick()
    }

    /** Раздать в фоне, не дожидаясь. */
    fun kick() {
        scope.launch {
            runCatching { feed() }
                .onFailure { android.util.Log.w("KemonosBulk", "handing waiting downloads over failed", it) }
        }
    }

    /**
     * Отдаёт ждущие, пока у загрузчика есть место.
     *
     * Возвращается, когда ждущих нет или место кончилось: следующее
     * освободится, когда докачается какая-нибудь загрузка, и тогда позовут снова.
     *
     * @return сколько записей отдано.
     */
    suspend fun feed(): Int {
        if (!feeding.tryLock()) return 0
        var handed = 0
        try {
            while (true) {
                val next = waiting().firstOrNull() ?: break
                if (!downloads.hasRoomNow()) break
                downloads.awaitDownloadSlot()
                /** Пока ждали места, запись могли остановить или удалить. */
                val current = waiting().firstOrNull { it.downloadId == next.downloadId } ?: continue
                /** Снятая с загрузчика, но не поставленная заново запись потерялась бы: доводим до конца. */
                val outcome = runCatching { withContext(NonCancellable) { restart(current) } }
                if (outcome.isSuccess) {
                    handed++
                } else {
                    /** Не берётся загрузчиком (кривая ссылка и т. п.): иначе она стояла бы первой вечно и держала остальных. */
                    runCatching { android.util.Log.w("KemonosBulk", "could not hand a waiting download over", outcome.exceptionOrNull()) }
                    tracked.updateRuntimeState(
                        downloadId = current.downloadId,
                        lastStatus = DownloadManager.STATUS_FAILED,
                        lastReason = null,
                        lastErrorLabel = outcome.exceptionOrNull()?.javaClass?.simpleName ?: "error",
                        lastSeenAtMs = System.currentTimeMillis(),
                    )
                }
            }
        } finally {
            feeding.unlock()
        }
        return handed
    }

    suspend fun waitingCount(): Int = waiting().size

    /** Only the waiting rows: asked twice for every file handed over, of thousands kept. */
    private suspend fun waiting(): List<TrackedDownload> = tracked.withErrorLabel(WAITING_LABEL)
        .sortedWith(compareBy<TrackedDownload>({ it.lastSeenAtMs ?: it.createdAtMs }, { it.createdAtMs }))
}
