package su.afk.kemonos.pawchive

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Приложение только для Pawchive.
 *
 * Войти, открыть избранных авторов, читать их посты и забирать файлы.
 * Других источников в этой сборке нет. Сами экраны и загрузка лежат в
 * :pawchive-core, здесь только точка входа.
 */
@HiltAndroidApp
class PawApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var startup: PawStartup

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        startup.apply()
    }
}
