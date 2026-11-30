package su.afk.kemonos.pawchive

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.runBlocking
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.preferences.site.ISelectedSiteUseCase
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.preferences.ui.IUiSettingsWriter
import javax.inject.Inject

/**
 * Приложение только для Pawchive.
 *
 * Войти, открыть избранных авторов, читать их посты и забирать файлы.
 * Других источников в этой сборке нет.
 */
@HiltAndroidApp
class PawApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var selectedSite: ISelectedSiteUseCase

    @Inject
    lateinit var uiSettings: IUiSettingsWriter

    @Inject
    lateinit var pawSettings: PawSettingsStore

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()

        /**
         * Источник пишется до первого кадра: общие экраны спрашивают его сразу.
         *
         * Папка загрузок — только при первом запуске. Дальше её выбирает
         * пользователь, и повторный старт не должен затирать этот выбор.
         */
        runBlocking {
            uiSettings.setEnabledSites(setOf(PawSite.SITE))
            uiSettings.setDefaultSite(PawSite.SITE)
            selectedSite.setSite(PawSite.SITE)
            if (!pawSettings.read().defaultsApplied) {
                uiSettings.setDownloadFolderMode(DownloadFolderMode.CREATOR_POST_ID)
                uiSettings.setAddServiceName(false)
                uiSettings.setDownloadRootFolder(PawSite.DOWNLOAD_ROOT)
                uiSettings.setDownloadConcurrency(5)
                uiSettings.setDownloadWifiOnly(false)
                uiSettings.setCoilCacheSizeMb(300)
                pawSettings.markDefaultsApplied()
            }
        }
    }
}
