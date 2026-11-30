package su.afk.kemonos.main.route

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import coil3.ImageLoader
import su.afk.kemonos.error.error.ErrorMapper
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.error.error.LocalErrorMapper
import su.afk.kemonos.main.api.IMainRoutingGraph
import su.afk.kemonos.main.route.bottomBar.BottomNavigationBar
import su.afk.kemonos.main.route.topBar.BulkDownloadProgressBar
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import su.afk.kemonos.navigation.AppNavHost
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.preferences.ui.AppThemeMode
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.preferences.ui.UiSettingModel
import su.afk.kemonos.ui.imageLoader.LocalAppImageLoader
import su.afk.kemonos.ui.theme.KemonosTheme
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MainRoutingGraph @Inject constructor(
    private val domainResolver: IDomainResolver,
    private val imageLoader: ImageLoader,
    private val errorHandler: IErrorHandlerUseCase,
    private val navManager: NavigationManager,
    private val uiSetting: IUiSettingsReader,
    private val registrars: Set<@JvmSuppressWildcards NavRegistrar>,
    private val bulkProgress: IBulkDownloadProgress,
    private val bulkQueue: IBulkDownloadQueue,
    private val pikPakEnqueuer: IPikPakTransferEnqueuer,
) : IMainRoutingGraph {

    @Composable
    override fun MainGraph() {
        val settings by uiSetting.prefs.collectAsState(initial = UiSettingModel())
        val systemDark = isSystemInDarkTheme()
        val darkTheme = when (settings.appThemeMode) {
            AppThemeMode.SYSTEM -> systemDark
            AppThemeMode.LIGHT -> false
            AppThemeMode.DARK -> true
        }

        KemonosTheme(darkTheme = darkTheme) {
            val inTabs = navManager.startAppBackStack.isEmpty()
            val progress by bulkProgress.state.collectAsState()
            val queued by bulkQueue.entries.collectAsState()

            /**
             * Локали объявлены вокруг всего Scaffold, а не только вокруг его
             * содержимого: полоса загрузки живёт в topBar и тоже собирает
             * ссылки на аватары через резолвер зеркала.
             */
            CompositionLocalProvider(
                LocalDomainResolver provides domainResolver,
                LocalAppImageLoader provides imageLoader,
                LocalErrorMapper provides ErrorMapper { t -> errorHandler.parse(t) },
            ) {
                Scaffold(
                    modifier = Modifier.Companion,
                    contentWindowInsets = WindowInsets(0),
                    containerColor = MaterialTheme.colorScheme.background,
                    /** Над любым экраном: загрузка идёт и когда экран автора закрыт. */
                    topBar = {
                        progress?.let {
                            BulkDownloadProgressBar(
                                state = it,
                                queued = queued,
                                onStopAll = ::stopAllDownloads,
                                onCancelReservation = { entry -> bulkQueue.cancel(entry.key) },
                            )
                        }
                    },
                    bottomBar = {
                        if (inTabs) {
                            BottomNavigationBar(
                                currentTab = navManager.currentTab,
                                onTabClick = { tab -> navManager.switchTab(tab) },
                            )
                        }
                    },
                ) { padding ->
                    AppNavHost(
                        navManager = navManager,
                        registrars = registrars,
                        modifier = Modifier.fillMaxSize().padding(padding),
                    )
                }
            }
        }
    }
    /**
     * Снимает всю текущую работу: заявки, подготовку постов и переносы.
     *
     * Своя область, а не композиция: нажатие переживает уход с экрана, на
     * котором была нажата кнопка.
     */
    private fun stopAllDownloads() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            bulkQueue.clear()
            runCatching { pikPakEnqueuer.cancelAll() }
                .onFailure { android.util.Log.w("KemonosBulk", "stop all failed", it) }
        }
    }

}