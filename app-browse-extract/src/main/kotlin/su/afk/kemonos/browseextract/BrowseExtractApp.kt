package su.afk.kemonos.browseextract

import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import su.afk.kemonos.pawchive.PawStartup
import kotlinx.coroutines.runBlocking
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.preferences.ui.IUiSettingsWriter
import javax.inject.Inject

@HiltAndroidApp
class BrowseExtractApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** Pawchive's own first-run setup: source, download root, folder layout. */
    @Inject
    lateinit var pawStartup: PawStartup

    @Inject
    lateinit var pawSettings: PawSettingsStore

    @Inject
    lateinit var uiSettings: IUiSettingsWriter

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        pawStartup.apply()
        applyOwnDefaults()
    }

    /**
     * This app saves to /storage/emulated/0/Pawchiv/<creator>/<post>/, a
     * folder the person keeps for it, and never into Download. Applied once,
     * so a later change in the download settings stays.
     *
     * Version 1 saved at the top of storage; version 2 replaces that.
     */
    private fun applyOwnDefaults() {
        val prefs = getSharedPreferences("app_defaults", Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_VERSION, 0) < DEFAULTS_VERSION) {
            pawSettings.setPlaceAtStorageRoot(false)
            runBlocking { uiSettings.setDownloadRootFolder(SAVE_FOLDER) }
            prefs.edit().putInt(KEY_VERSION, DEFAULTS_VERSION).apply()
        }
    }

    companion object {
        /** /storage/emulated/0/<this>. */
        const val SAVE_FOLDER = "Pawchiv"
        private const val KEY_VERSION = "defaults_version"
        private const val DEFAULTS_VERSION = 2
    }
}
