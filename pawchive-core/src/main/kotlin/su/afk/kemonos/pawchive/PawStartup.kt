package su.afk.kemonos.pawchive

import kotlinx.coroutines.runBlocking
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.preferences.site.ISelectedSiteUseCase
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.preferences.ui.IUiSettingsWriter
import javax.inject.Inject

/**
 * Что сборка с Pawchive делает при старте процесса.
 *
 * Вынесено из Application, чтобы этим же пользовались все приложения,
 * в которые встроен Pawchive: у каждого свой Application, а настройка одна.
 */
class PawStartup @Inject constructor(
    private val selectedSite: ISelectedSiteUseCase,
    private val uiSettings: IUiSettingsWriter,
    private val pawSettings: PawSettingsStore,
) {

    /**
     * Источник пишется до первого кадра: общие экраны спрашивают его сразу.
     *
     * Папка загрузок — только при первом запуске. Дальше её выбирает
     * пользователь, и повторный старт не должен затирать этот выбор.
     */
    fun apply() = runBlocking {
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
