package su.afk.kemonos.pawchive.download

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import su.afk.kemonos.download.api.IDownloadCompletionListener
import su.afk.kemonos.pawchive.archive.PawDownloadFinisher
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Готовые загрузки, которых не ждёт ни одна очередь: перенос на место и
 * распаковка без экрана.
 *
 * Такие бывают трёх видов: перезапущенные из списка загрузок, докачанные,
 * пока приложение обновлялось, и оставшиеся от очереди, которая уже
 * закончилась. Раньше их забирал только открытый экран.
 */
@Singleton
class PawSweeper @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val scheduler: PawDownloadScheduler,
    private val finisher: PawDownloadFinisher,
) {

    /**
     * Переносит и распаковывает готовое, если ни одна очередь не идёт.
     *
     * Идущая очередь переносит свои файлы сама — с текстами постов, где
     * бывают пароли архивов, — а закончив, зовёт этот обход ([request]).
     * Заберись он раньше, её архив распаковался бы без пароля.
     *
     * @param lookInDownloader false — только довести оборванные распаковки:
     * у загрузчика заведомо ничего не ждёт.
     * @return сколько файлов перенесено или распаковано заново.
     */
    suspend fun sweepIfIdle(lookInDownloader: Boolean = true): Int {
        if (scheduler.unfinishedScans() > 0) {
            /**
             * Идёт очередь: её архивы ей и остаются, а картинки и видео пароля
             * не ждут — их видно сразу, а не после её конца.
             */
            return if (lookInDownloader) finisher.sweepFinished(archivesToo = false) else 0
        }
        var total = finisher.resumeInterrupted()
        if (!lookInDownloader) return total
        repeat(MAX_PASSES) {
            /** Пока шёл проход, могла докачаться следующая. */
            val moved = finisher.sweepFinished()
            total += moved
            if (moved == 0) return total
        }
        return total
    }

    /**
     * То же в фоне, через WorkManager: после обновления приложения, когда
     * докачалась загрузка, в конце очереди.
     *
     * Ещё не начавшийся обход увидит и этот файл, поэтому второй не ставится.
     * Идущий мог уже пройти мимо — тогда следующий встаёт за ним.
     */
    suspend fun request(delayMs: Long = DEFAULT_DELAY_MS) {
        val manager = WorkManager.getInstance(context)
        val existing = manager.getWorkInfosForUniqueWorkFlow(WORK_NAME).first()
        if (existing.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return
        val policy = if (existing.any { it.state == WorkInfo.State.RUNNING }) {
            ExistingWorkPolicy.APPEND_OR_REPLACE
        } else {
            ExistingWorkPolicy.KEEP
        }
        val work = OneTimeWorkRequestBuilder<PawSweepWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(WORK_TAG)
            .build()
        manager.enqueueUniqueWork(WORK_NAME, policy, work)
    }

    companion object {
        const val WORK_NAME = "pawchive-sweep"
        const val WORK_TAG = "pawchive-sweep"

        /**
         * С задержкой: очередь зовёт обход за мгновение до своего конца, и
         * сразу он счёл бы её идущей. Заодно соседние загрузки, докачанные
         * одна за другой, уходят одним обходом.
         */
        const val DEFAULT_DELAY_MS = 3_000L
        private const val MAX_PASSES = 5
    }
}

@HiltWorker
class PawSweepWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val sweeper: PawSweeper,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching { sweeper.sweepIfIdle() }
            .onSuccess { done -> if (done > 0) Log.i(TAG, "moved or unpacked $done files no queue was waiting for") }
            .onFailure { Log.w(TAG, "sweep failed", it) }
        return Result.success()
    }

    private companion object {
        const val TAG = "PawchiveDownload"
    }
}

/**
 * Обновление приложения посреди загрузки.
 *
 * Установщик убивает процесс. Системный загрузчик своё докачивает, а
 * WorkManager поднимает оборванные очереди снова — но только когда его
 * самого кто-нибудь запустит, и то после паузы до повтора. Здесь очереди
 * начинаются заново сразу ([PawDownloadScheduler.restartInterrupted]): пока
 * система ещё позволяет только что обновлённому приложению показать
 * уведомление загрузки (без него очередь останавливают через десять минут,
 * и каждый перезапуск начинает обход ленты с начала).
 *
 * Очередь, поднятая заново, сама дожидается файлов, отданных загрузчику до
 * обновления ([PawDownloadFinisher.unfinishedFor]), и доводит оборванную
 * распаковку. Что не принадлежит ни одной очереди, забирает [PawSweeper].
 */
@AndroidEntryPoint
class PawUpdateReceiver : BroadcastReceiver() {

    @Inject
    lateinit var sweeper: PawSweeper

    @Inject
    lateinit var scheduler: PawDownloadScheduler

    @Inject
    lateinit var queue: su.afk.kemonos.download.api.IDownloadQueueControl

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        scope.launch {
            try {
                /** Первый вызов поднимает WorkManager: очереди, записей о которых нет (их ставила прежняя версия), он поднимет сам. */
                WorkManager.getInstance(context.applicationContext)
                val restarted = scheduler.restartInterrupted()
                /** Ждущие места в списке («В очереди») — тоже: качаться может быть нечему, и позвать их больше некому. */
                queue.kickWaiting()
                sweeper.request(AFTER_UPDATE_DELAY_MS)
                Log.i(TAG, "app updated: $restarted interrupted queues started again, sweep requested")
            } catch (error: Exception) {
                Log.w(TAG, "resume after update failed", error)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "PawchiveDownload"

        /** Очередям — время подняться: обход их файлы не трогает, пока они идут. */
        const val AFTER_UPDATE_DELAY_MS = 10_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * Докачанная загрузка — повод для обхода: вдруг её никто не ждёт.
 *
 * Пока в этом процессе идёт очередь, обход не ставится: её переносчик сам
 * забирает и свои файлы, и чужие готовые ([PawDownloadWorker]). Прежде каждый
 * докачанный файл ставил отдельную работу, и каждая перечитывала весь список
 * загрузок — тысячи строк — ради одного файла.
 */
@Singleton
class PawDownloadCompletion @Inject constructor(
    private val sweeper: PawSweeper,
    private val scheduler: PawDownloadScheduler,
    private val downloads: su.afk.kemonos.download.api.IDownloadRows,
) : IDownloadCompletionListener {

    override suspend fun onDownloadFinished(downloadId: Long) {
        val succeeded = runCatching {
            downloads.rows(listOf(downloadId))[downloadId]?.status == DownloadManager.STATUS_SUCCESSFUL
        }.getOrDefault(false)
        if (!succeeded || scheduler.isRunningHere()) return
        sweeper.request()
        Log.i(TAG, "download $downloadId finished: sweep requested")
    }

    private companion object {
        const val TAG = "PawchiveDownload"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawResumeModule {
    @Binds
    @IntoSet
    abstract fun bindCompletion(impl: PawDownloadCompletion): IDownloadCompletionListener
}
