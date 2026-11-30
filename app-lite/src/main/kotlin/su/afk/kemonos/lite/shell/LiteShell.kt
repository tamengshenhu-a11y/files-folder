package su.afk.kemonos.lite.shell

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
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.lite.R
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.error.error.ErrorMapper
import su.afk.kemonos.error.error.LocalErrorMapper
import su.afk.kemonos.ui.imageLoader.LocalAppImageLoader
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.navigation.tab.BottomTab
import su.afk.kemonos.ui.theme.KemonosTheme
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Оболочка облегчённой сборки: три вкладки и ничего больше.
 *
 * Своя, а не общая: в общей жёстко зашиты четыре вкладки и стартовый экран
 * проверок, а здесь ни поиска, ни лент, ни проверять нечего. Экраны при этом
 * те же самые — их приносят registrar'ы включённых фич.
 */
@Singleton
class LiteShell @Inject constructor(
    private val navManager: NavigationManager,
    private val registrars: Set<@JvmSuppressWildcards NavRegistrar>,
    private val imageLoader: ImageLoader,
    private val domainResolver: IDomainResolver,
    private val errorHandler: IErrorHandlerUseCase,
) {

    /**
     * Общие экраны ждут эти локали снаружи.
     *
     * В основном приложении их объявляет его оболочка; своя обязана сделать
     * то же самое, иначе первый же экран с аватаром падает на «ImageLoader is
     * not provided».
     */
    @Composable
    fun Content() {
        KemonosTheme {
            CompositionLocalProvider(
                LocalAppImageLoader provides imageLoader,
                LocalDomainResolver provides domainResolver,
                LocalErrorMapper provides ErrorMapper { t -> errorHandler.parse(t) },
            ) {
                LiteNavHost(navManager = navManager, registrars = registrars)
            }
        }
    }
}

private val VISIBLE_TABS = listOf(
    BottomTab.FAVORITES,
    BottomTab.PROFILE,
)

@Composable
private fun LiteNavHost(
    navManager: NavigationManager,
    registrars: Set<@JvmSuppressWildcards NavRegistrar>,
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
         * В основном приложении на нём висит экран начальных проверок, и пока
         * он не закончит, вкладок не видно. Проверять здесь нечего, а непустой
         * стек закрыл бы вкладки навсегда.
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
        bottomBar = {
            NavigationBar {
                VISIBLE_TABS.forEach { tab ->
                    NavigationBarItem(
                        selected = navManager.currentTab == tab,
                        onClick = { navManager.switchTab(tab) },
                        icon = { Icon(tab.icon(), contentDescription = null) },
                        label = { Text(stringResource(tab.labelRes())) },
                    )
                }
            }
        },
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

private fun BottomTab.icon(): ImageVector = when (this) {
    BottomTab.PROFILE -> Icons.Default.Person
    else -> Icons.Default.Star
}

private fun BottomTab.labelRes(): Int = when (this) {
    BottomTab.PROFILE -> R.string.lite_tab_account
    else -> R.string.lite_tab_favorites
}
