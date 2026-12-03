package su.afk.kemonos.vault

import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import su.afk.kemonos.pawchive.PawStartup
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.preferences.ui.IUiSettingsWriter
import su.afk.kemonos.vault.files.VaultDirectory
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.store.VaultSession
import su.afk.kemonos.vault.store.VaultUploader
import javax.inject.Inject

@HiltAndroidApp
class VaultApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** Pawchive's own first-run setup: source, download root, folder layout. */
    @Inject
    lateinit var pawStartup: PawStartup

    @Inject
    lateinit var pawSettings: PawSettingsStore

    @Inject
    lateinit var uiSettings: IUiSettingsWriter

    @Inject
    lateinit var vaultRoot: VaultRoot

    @Inject
    lateinit var uploader: VaultUploader

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        pawStartup.apply()
        applyOwnDefaults()
        /** The wallpaper service and other code without injection reach the vault through this. */
        VaultDirectory.root = vaultRoot
        VaultUploader.ensureChannel(this)
        scope.launch {
            /** Work folders of an unpack or an edit the app was closed during (nothing runs yet at start): plain copies, never kept. */
            vaultRoot.clearWork()
            uploader.cleanTemp()
            /** Anything left waiting from the last run goes up as soon as there is a network. */
            uploader.kick()
        }
    }

    /**
     * Downloads never go to shared storage here (they wait in the app's own
     * private folder until they are encrypted and uploaded), so the save
     * folder only names the vault. Applied once, so a later change in the
     * download settings stays.
     */
    private fun applyOwnDefaults() {
        val prefs = getSharedPreferences("app_defaults", Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_VERSION, 0) < DEFAULTS_VERSION) {
            pawSettings.setPlaceAtStorageRoot(false)
            runBlocking { uiSettings.setDownloadRootFolder(VaultSession.ROOT_NAME) }
            prefs.edit().putInt(KEY_VERSION, DEFAULTS_VERSION).apply()
        }
    }

    private companion object {
        const val KEY_VERSION = "defaults_version"
        const val DEFAULTS_VERSION = 1
    }
}
