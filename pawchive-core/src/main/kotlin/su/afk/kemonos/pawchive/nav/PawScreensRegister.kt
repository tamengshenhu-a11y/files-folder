package su.afk.kemonos.pawchive.nav

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pawchive.PawDestination
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.account.PawAccountScreen
import su.afk.kemonos.pawchive.account.PawAccountViewModel
import su.afk.kemonos.pawchive.home.CreatorsScreen
import su.afk.kemonos.pawchive.home.CreatorsViewModel
import su.afk.kemonos.pawchive.posts.PostsScreen
import su.afk.kemonos.pawchive.posts.PostsViewModel
import su.afk.kemonos.pawchive.settings.PawSettingsScreen
import su.afk.kemonos.pawchive.settings.PawSettingsViewModel
import su.afk.kemonos.ui.presenter.baseScreen.CenterBackTopBar
import javax.inject.Inject

/** Экраны, которые есть только в сборке Pawchive. */
class PawScreensRegister @Inject constructor() : NavRegistrar {

    override fun register(builder: EntryProviderScope<NavKey>, nav: NavigationManager) = with(builder) {
        entry<PawDestination.Creators> {
            val viewModel = hiltViewModel<CreatorsViewModel>()
            val state by viewModel.state.collectAsState()

            CreatorsScreen(
                state = state,
                onRefresh = viewModel::refresh,
                onOpenAccount = viewModel::openAccount,
                onOpenCreator = viewModel::openCreator,
                onDownloadCreator = viewModel::downloadCreator,
                onSort = viewModel::onSort,
                onLevelPick = viewModel::onLevelPick,
                onLevelQuery = viewModel::onLevelQuery,
                onLevelApplyBelow = viewModel::onLevelApplyBelow,
                onLevelReset = viewModel::onLevelReset,
            )
        }

        entry<PawDestination.Posts> { key ->
            val viewModel = hiltViewModel<PostsViewModel, PostsViewModel.Factory>(
                creationCallback = { factory -> factory.create(key) },
            )
            val state by viewModel.state.collectAsState()

            PostsScreen(
                state = state,
                memoryKey = "${key.service}|${key.creatorId}",
                onBack = viewModel::back,
                onRefresh = viewModel::refresh,
                onLoadMore = viewModel::loadMore,
                onOpenPost = viewModel::openPost,
                onDownloadPost = viewModel::downloadPost,
                onStartSelecting = viewModel::startSelecting,
                onStopSelecting = viewModel::stopSelecting,
                onToggleSelected = viewModel::toggleSelected,
                onSelectAll = viewModel::selectAllLoaded,
                onDownloadSelected = viewModel::downloadSelected,
                onLevelPick = viewModel::onLevelPick,
                onLevelQuery = viewModel::onLevelQuery,
                onLevelReset = viewModel::onLevelReset,
                onAskForget = viewModel::askForget,
                onConfirmForget = viewModel::confirmForget,
                onDismissForget = viewModel::dismissForget,
            )
        }

        entry<PawDestination.Account> {
            val viewModel = hiltViewModel<PawAccountViewModel>()
            val state by viewModel.state.collectAsState()

            PawAccountScreen(
                state = state,
                onUsername = viewModel::onUsername,
                onPassword = viewModel::onPassword,
                onSignIn = viewModel::signIn,
                onSignOut = viewModel::signOut,
                onSiteUrl = viewModel::onSiteUrl,
                onFileHost = viewModel::onFileHost,
                onSaveUrls = viewModel::saveUrls,
                onOpenSettings = viewModel::openSettings,
            )
        }

        entry<PawDestination.Settings> {
            val viewModel = hiltViewModel<PawSettingsViewModel>()
            val settingsContext = androidx.compose.ui.platform.LocalContext.current
            val state by viewModel.state.collectAsState()
            PawSettingsScreen(
                state = state,
                onBack = viewModel::back,
                onConcurrency = viewModel::setConcurrency,
                onWifiOnly = viewModel::setWifiOnly,
                onFolderMode = viewModel::setFolderMode,
                onRootFolder = viewModel::setRootFolder,
                onSaveRoot = viewModel::saveRootFolder,
                onAddService = viewModel::setAddServiceName,
                onToggleKind = viewModel::toggleKind,
                onThumb = viewModel::setThumb,
                onCacheMb = viewModel::setCacheMb,
                onClearCache = viewModel::clearCache,
                onDeleteArchive = viewModel::setDeleteArchive,
                onMoveExisting = viewModel::moveExisting,
                onRefreshStorage = viewModel::refreshStorage,
                onStorageRoot = viewModel::setPlaceAtStorageRoot,
                onClearLedger = viewModel::clearLedger,
                onClearUnavailable = viewModel::clearUnavailable,
                onOpenDriveAccounts = {
                    viewModel.driveAccountsIntent(settingsContext)?.let(settingsContext::startActivity)
                },
            )
        }

        entry<PawDestination.Unavailable> {
            Unavailable(onBack = { nav.back() })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Unavailable(onBack: () -> Unit) {
    Scaffold(
        topBar = {
            CenterBackTopBar(
                title = stringResource(R.string.paw_unavailable_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
        ) {
            Text(
                text = stringResource(R.string.paw_unavailable_body),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
