package su.afk.kemonos.pawchive.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ставит обход ленты в WorkManager.
 *
 * Повтор того же запроса не создаёт вторую работу: файлы, которые уже отданы
 * системному загрузчику, при перезапуске пропускаются, а недокачанное он
 * продолжает сам.
 */
@Singleton
class PawDownloadScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val gate: PawDownloadGate,
) {

    fun enqueue(request: PawDownloadRequest) {
        if (request.kinds.isEmpty()) return
        gate.clearSkipped()

        val work = OneTimeWorkRequestBuilder<PawDownloadWorker>()
            .setInputData(request.copy(runToken = gate.current()).toWorkData())
            .addTag(WORK_TAG)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            request.uniqueName(),
            ExistingWorkPolicy.KEEP,
            work,
        )
    }

    fun cancelAll() {
        gate.cancel()
        WorkManager.getInstance(context).cancelAllWorkByTag(WORK_TAG)
    }

    companion object {
        const val WORK_TAG = "pawchive-download"
    }
}
