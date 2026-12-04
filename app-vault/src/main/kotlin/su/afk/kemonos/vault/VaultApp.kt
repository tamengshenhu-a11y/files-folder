package su.afk.kemonos.vault

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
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
import su.afk.kemonos.vault.store.TransferJobs
import su.afk.kemonos.vault.store.VaultImporter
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

    @Inject
    lateinit var importer: VaultImporter

    @Inject
    lateinit var downloads: su.afk.kemonos.download.api.IDownloadUtil

    @Inject
    lateinit var cache: su.afk.kemonos.vault.store.VaultCache

    /**
     * Android asks for memory back (another app, a game, needs it): the
     * heads kept in memory go, as they come back from disk in a moment.
     * Coil empties its own picture cache by itself.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        cache.trimMemory(level)
    }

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
        watchScreen()
        /** Every 15 minutes: files waiting and nothing sending start a pass, whatever was lost before. */
        VaultUploader.ensureCheck(this)
        scope.launch {
            /** Work folders of an unpack or an edit the app was closed during (nothing runs yet at start): plain copies, never kept. */
            vaultRoot.clearWork()
            uploader.cleanTemp()
            /** Anything left waiting from the last run goes up as soon as there is a network. */
            uploader.kick()
            /**
             * Single downloads and restarts the last run left half done go on
             * from where they stopped (a queue resumes its own files too; the
             * downloader starts each only once).
             */
            runCatching { downloads.resumeAllInterrupted() }
                .onFailure { android.util.Log.w("PfileVault", "resuming downloads failed", it) }
        }
    }

    /**
     * Whether the app is on the screen: only then may the long transfer job
     * start (Android 14+), and coming back resets Android's daily time for
     * foreground services, so what waits (and a requested import) goes on at
     * once at full pace.
     */
    private fun watchScreen() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0

            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0) {
                    TransferJobs.visible = true
                    uploader.appShown()
                    importer.appShown()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) TransferJobs.visible = false
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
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
