package su.afk.kemonos.di

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import su.afk.kemonos.creatorProfile.work.CreatorSync
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.pikpak.work.PikPakCacheWorker
import su.afk.kemonos.di.crash.CrashReportEntryPoint
import su.afk.kemonos.ui.shared.cleanupSharedMediaCache
import java.util.concurrent.Executors
import javax.inject.Inject

/**
 * [Configuration.Provider] нужен, чтобы воркеры переноса в PikPak получали
 * зависимости через Hilt: фабрика по умолчанию умеет только пустой конструктор.
 */
@HiltAndroidApp
class App : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var bulkQueue: IBulkDownloadQueue

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            /**
             * Пул заведомо шире, чем максимум одновременных переносов: сколько
             * файлов реально идёт параллельно, решает PikPakConcurrencyGovernor
             * по состоянию сети. Пул по умолчанию упёрся бы в число ядер и
             * сделал бы этот расчёт бессмысленным.
             */
            .setExecutor(Executors.newFixedThreadPool(WORKER_POOL_SIZE))
            .build()

    override fun onCreate() {
        super.onCreate()
        cleanupSharedMediaCache(this)
        val crashEntryPoint = EntryPointAccessors.fromApplication(this, CrashReportEntryPoint::class.java)
        crashEntryPoint.crashReportManager().install()

        /** Авторы, которых уже качали, догружаются сами, когда у них что-то выходит. */
        CreatorSync.schedule(this)

        /** Черновики убитых воркеров иначе копятся в кэше до переустановки. */
        PikPakCacheWorker.schedule(this)

        /** Заявки пережили смерть процесса — работу под них надо поставить заново. */
        bulkQueue.resume()
    }
}

private const val WORKER_POOL_SIZE = 8
