package su.afk.kemonos.pawchive.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import coil3.ImageLoader
import su.afk.kemonos.error.error.ErrorMapper
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.error.error.LocalErrorMapper
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.navigation.tab.BottomTab
import kotlinx.coroutines.flow.first
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.pawchive.storage.PawStoragePrompt
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.ui.imageLoader.LocalAppImageLoader
import su.afk.kemonos.ui.theme.KemonosTheme
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Оболочка сборки Pawchive: авторы, загрузки и аккаунт.
 *
 * Своя, а не общая: в общей жёстко зашиты четыре вкладки и стартовый экран
 * проверок. Экраны при этом общие там, где они уже умеют нужное, — пост и
 * список загрузок приносят registrar'ы своих фич.
 */
@Singleton
class PawShell @Inject constructor(
    private val navManager: NavigationManager,
    private val registrars: Set<@JvmSuppressWildcards NavRegistrar>,
    private val imageLoader: ImageLoader,
    private val domainResolver: IDomainResolver,
    private val errorHandler: IErrorHandlerUseCase,
    private val settingsStore: PawSettingsStore,
    private val uiSettings: IUiSettingsReader,
) {

    @Composable
    fun Content() {
        KemonosTheme {
            Providers {
                PawNavHost(navManager = navManager, registrars = registrars) { current, select ->
                    NavigationBar {
                        VISIBLE_TABS.forEach { tab ->
                            NavigationBarItem(
                                selected = current == tab,
                                onClick = { select(tab) },
                                icon = { Icon(tab.icon(), contentDescription = null) },
                                label = { Text(stringResource(tab.labelRes())) },
                            )
                        }
                    }
                }
                StoragePrompt()
            }
        }
    }

    /**
     * То, что экранам Pawchive нужно вокруг себя: загрузчик картинок, адреса
     * источника и разбор ошибок. Тему задаёт тот, кто встраивает.
     */
    @Composable
    fun Providers(content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalAppImageLoader provides imageLoader,
            LocalDomainResolver provides domainResolver,
            LocalErrorMapper provides ErrorMapper { t -> errorHandler.parse(t) },
            content = content,
        )
    }

    /**
     * Экраны Pawchive без своей нижней панели: переключатель вкладок
     * рисует [tabBar], например внутри чужой вкладки.
     */
    @Composable
    fun Embedded(
        modifier: Modifier = Modifier,
        tabBar: @Composable (current: BottomTab, select: (BottomTab) -> Unit) -> Unit,
    ) {
        PawNavHost(navManager = navManager, registrars = registrars, modifier = modifier, tabBar = tabBar)
    }

    @Composable
    fun StoragePrompt() {
        PawStoragePrompt(store = settingsStore) {
            uiSettings.prefs.first().downloadRootFolder.ifBlank { PawSite.DOWNLOAD_ROOT }
        }
    }

    /** Текущая вкладка Pawchive. Читается из композиции и обновляет её. */
    val currentTab: BottomTab get() = navManager.currentTab

    /** Повторный выбор той же вкладки возвращает её к корню, как в нижней панели. */
    fun selectTab(tab: BottomTab) = navManager.switchTab(tab)

    companion object {
        val VISIBLE_TABS = listOf(
            BottomTab.FAVORITES,
            BottomTab.POSTS,
            BottomTab.PROFILE,
        )
    }
}

@Composable
private fun PawNavHost(
    navManager: NavigationManager,
    registrars: Set<@JvmSuppressWildcards NavRegistrar>,
    modifier: Modifier = Modifier,
    tabBar: @Composable (current: BottomTab, select: (BottomTab) -> Unit) -> Unit,
) {
    val startStack = rememberNavBackStack(navManager.mainDest)

    val tabStacks = BottomTab.entries.associateWith { tab ->
        key(tab) { rememberNavBackStack(navManager.roots.getValue(tab)) }
    }

    LaunchedEffect(startStack, tabStacks) {
        navManager.attachBackStacks(startAppBackStack = startStack, tabStacks = tabStacks)

        /**
         * Стартовый стек тут же опустошается.
         *
         * В основном приложении на нём висит экран начальных проверок. Проверять
         * здесь нечего, а непустой стек закрыл бы вкладки навсегда.
         */
        startStack.clear()
    }

    val provider = remember(registrars, navManager) {
        entryProvider<NavKey> {
            registrars.forEach { it.register(this, navManager) }
        }
    }

    val entriesByTab = BottomTab.entries.associateWith { tab ->
        key(tab) {
            rememberDecoratedNavEntries(
                backStack = tabStacks.getValue(tab),
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                entryProvider = provider,
            )
        }
    }

    val entries: List<NavEntry<NavKey>> = entriesByTab.getValue(navManager.currentTab)

    Scaffold(
        modifier = modifier,
        bottomBar = { tabBar(navManager.currentTab) { tab -> navManager.switchTab(tab) } },
    ) { padding ->
        NavDisplay(
            entries = entries,
            onBack = { navManager.back() },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        )
    }
}

fun BottomTab.icon(): ImageVector = when (this) {
    BottomTab.PROFILE -> Icons.Default.Person
    BottomTab.POSTS -> Icons.Default.Download
    else -> Icons.Default.Star
}

fun BottomTab.labelRes(): Int = when (this) {
    BottomTab.PROFILE -> R.string.paw_tab_account
    BottomTab.POSTS -> R.string.paw_tab_downloads
    else -> R.string.paw_tab_creators
}
