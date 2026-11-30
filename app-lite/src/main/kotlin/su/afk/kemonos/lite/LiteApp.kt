package su.afk.kemonos.lite

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.runBlocking
import su.afk.kemonos.preferences.site.ISelectedSiteUseCase
import su.afk.kemonos.preferences.ui.IUiSettingsWriter
import javax.inject.Inject

/**
 * Приложение «только скачать».
 *
 * Ни очереди авторов, ни переноса в облако, ни синхронизации — всего этого в
 * сборке нет. Остаётся только то, ради чего её собирали: войти, открыть
 * избранного автора, выбрать файлы и забрать их на устройство.
 */
@HiltAndroidApp
class LiteApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var selectedSite: ISelectedSiteUseCase

    @Inject
    lateinit var uiSettings: IUiSettingsWriter

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()

        /**
         * Источник здесь один, и записать это надо до первого кадра.
         *
         * Общие экраны спрашивают не «какой сайт выбран», а «какой сайт по
         * умолчанию» — и спрашивают сразу, как открылись. Асинхронная запись
         * не успевала: избранное успевало прочитать чужой сайт, открыть чужую
         * базу и показать пустой список.
         *
         * Отсюда runBlocking: это пара записей в настройки на старте процесса,
         * зато дальше ни один экран не увидит ничего, кроме нужного источника.
         */
        runBlocking {
            uiSettings.setEnabledSites(setOf(LiteSite.SITE))
            uiSettings.setDefaultSite(LiteSite.SITE)
            selectedSite.setSite(LiteSite.SITE)
        }
    }
}
