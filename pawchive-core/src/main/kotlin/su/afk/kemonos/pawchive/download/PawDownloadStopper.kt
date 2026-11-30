package su.afk.kemonos.pawchive.download

import android.content.Context
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import su.afk.kemonos.download.api.IDownloadQueueControl
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Что сейчас идёт.
 *
 * @param scanning работы, которые ещё обходят посты и ставят файлы.
 * @param downloading файлы у системного загрузчика: ждут, качаются или на паузе.
 */
data class PawDownloadActivity(val scanning: Int, val downloading: Int) {
    val busy: Boolean get() = scanning > 0 || downloading > 0
}

/**
 * Полная остановка: и обход постов, и сами загрузки.
 *
 * «Остановить всё» на экране загрузок снимает только то, что уже у системного
 * загрузчика, — обход ленты при этом продолжает ставить новые файлы. Здесь
 * сначала отменяется обход (номер запуска растёт, и поднятая заново работа
 * тоже выходит), потом останавливаются загрузки. Остановленные помечаются
 * как остановленные пользователем: «Перезапустить все» вернёт их.
 */
@Singleton
class PawDownloadStopper @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val scheduler: PawDownloadScheduler,
    private val queue: IDownloadQueueControl,
) {
    val activity: Flow<PawDownloadActivity> = combine(
        WorkManager.getInstance(context)
            .getWorkInfosByTagFlow(PawDownloadScheduler.WORK_TAG)
            .map { infos -> infos.count { !it.state.isFinished } },
        queue.observeActiveCount(),
    ) { scanning, downloading -> PawDownloadActivity(scanning, downloading) }
        .distinctUntilChanged()

    suspend fun stopEverything() {
        scheduler.cancelAll()
        queue.stopAll()
        /**
         * Работа могла как раз отдавать файл загрузчику, когда её отменили:
         * второй проход снимает то, что успело встать после первого.
         */
        delay(SECOND_PASS_MS)
        queue.stopAll()
    }

    private companion object {
        const val SECOND_PASS_MS = 1_500L
    }
}
