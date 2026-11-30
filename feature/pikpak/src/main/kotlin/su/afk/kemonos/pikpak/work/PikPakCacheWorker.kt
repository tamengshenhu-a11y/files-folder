package su.afk.kemonos.pikpak.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer

/**
 * Уборка брошенных черновиков при запуске приложения.
 *
 * Работой, а не корутиной в Application: обход кэша на десятки гигабайт живёт
 * дольше, чем система разрешает процессу без активного экрана.
 */
@HiltWorker
class PikPakCacheWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val enqueuer: IPikPakTransferEnqueuer,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching { enqueuer.clearStaleDrafts() }
            .onFailure { android.util.Log.w("KemonosBulk", "draft sweep failed", it) }

        pruneFinishedWork()

        return Result.success()
    }

    /**
     * Убирает историю доработавших задач.
     *
     * WorkManager хранит завершённые записи неделю, а массовая загрузка
     * создаёт задачу на каждый пост и на каждый файл: за одного автора их
     * набираются десятки тысяч, и база разрастается до полусотни мегабайт.
     * На текущую работу это не влияет — незавершённые записи не трогаются.
     */
    private fun pruneFinishedWork() {
        runCatching { WorkManager.getInstance(applicationContext).pruneWork() }
            .onFailure { android.util.Log.w("KemonosBulk", "prune failed", it) }
    }

    companion object {
        private const val NAME = "pikpak-cache-sweep"

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<PikPakCacheWorker>().build(),
            )
        }
    }
}
