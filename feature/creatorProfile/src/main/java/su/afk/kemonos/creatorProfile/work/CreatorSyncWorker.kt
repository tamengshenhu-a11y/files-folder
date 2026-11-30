package su.afk.kemonos.creatorProfile.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import su.afk.kemonos.creatorProfile.data.sync.CreatorSyncStore
import su.afk.kemonos.creatorProfile.domain.repository.ICreatorsRepository
import su.afk.kemonos.pikpak.api.BulkDownloadEntry
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import java.util.concurrent.TimeUnit

/**
 * Догружает авторов, у которых появились новые посты.
 *
 * Проверяется только первая страница ленты: массовая загрузка и так пропускает
 * то, что уже лежит в облаке, поэтому дешевле сравнить верхний пост и, если он
 * сменился, отдать автора очереди целиком.
 */
@HiltWorker
internal class CreatorSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val store: CreatorSyncStore,
    private val creators: ICreatorsRepository,
    private val queue: IBulkDownloadQueue,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val records = runCatching { store.all() }.getOrNull().orEmpty()
        if (records.isEmpty()) return Result.success()

        records.forEach { record ->
            /** Один недоступный автор не повод бросать остальных. */
            val newest = runCatching {
                creators.getProfilePosts(
                    service = record.service,
                    id = record.creatorId,
                    search = null,
                    tag = null,
                    offset = 0,
                ).firstOrNull()?.id
            }.getOrNull() ?: return@forEach

            if (newest == record.newestPostId) return@forEach

            android.util.Log.i(
                "KemonosBulk",
                "sync ${record.key} newest=$newest was=${record.newestPostId}",
            )

            queue.reserve(
                entry = BulkDownloadEntry(
                    key = record.key,
                    service = record.service,
                    creatorId = record.creatorId,
                    creatorName = record.creatorName,
                ),
                /** Раскладку архивов пользователь выбрал в прошлый раз: не переспрашиваем. */
                zipFlat = true,
            )
        }

        return Result.success()
    }

}

/** Единственное, что нужно снаружи модуля: включить фоновые задачи автора. */
object CreatorSync {

    private const val NAME = "creator-sync"
    private const val PERIOD_HOURS = 6L

    /**
     * KEEP, а не REPLACE: перезапуск приложения не должен сдвигать следующую
     * проверку и тем самым откладывать её бесконечно.
     */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<CreatorSyncWorker>(
            PERIOD_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
