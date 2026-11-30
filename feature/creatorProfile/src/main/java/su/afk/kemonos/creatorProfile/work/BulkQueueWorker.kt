package su.afk.kemonos.creatorProfile.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import su.afk.kemonos.creatorProfile.domain.useCase.BulkDownloadQueue

/**
 * Разбирает очередь авторов одного за другим.
 *
 * Работой, а не корутиной приложения: система замораживает процесс без
 * активного экрана через считанные секунды, и очередь тогда доходит только до
 * текущего автора.
 */
@HiltWorker
internal class BulkQueueWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val queue: BulkDownloadQueue,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        queue.drain(
            onCreatorStarted = { name, waiting ->
                /** Уведомление может быть запрещено: терять из-за этого очередь незачем. */
                runCatching {
                    setForeground(
                        BulkQueueNotifications.foregroundInfo(applicationContext, name, waiting)
                    )
                }
            }
        )

        return Result.success()
    }
}
