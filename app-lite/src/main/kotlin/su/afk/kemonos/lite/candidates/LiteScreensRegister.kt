package su.afk.kemonos.lite.candidates

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import su.afk.kemonos.lite.LiteDestination
import su.afk.kemonos.lite.account.LiteAccountScreen
import su.afk.kemonos.lite.account.LiteAccountViewModel
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import javax.inject.Inject

/** Экраны, которые есть только в облегчённой сборке. */
class LiteScreensRegister @Inject constructor() : NavRegistrar {

    override fun register(builder: EntryProviderScope<NavKey>, nav: NavigationManager) = with(builder) {
        entry<LiteDestination.Candidates> { key ->
            val viewModel = hiltViewModel<CandidatesViewModel, CandidatesViewModel.Factory>(
                creationCallback = { factory -> factory.create(key) },
            )
            val state by viewModel.state.collectAsState()

            CandidatesScreen(
                state = state,
                onToggleKind = viewModel::toggleKind,
                onToggle = viewModel::toggle,
                onSelectAllVisible = viewModel::selectAllVisible,
                onClearSelection = viewModel::clearSelection,
                onDownload = viewModel::downloadSelected,
                onStop = viewModel::stopDownloads,
                onOpenPost = viewModel::openPost,
                onRetry = viewModel::load,
            )
        }

        entry<LiteDestination.Account> {
            val viewModel = hiltViewModel<LiteAccountViewModel>()
            val state by viewModel.state.collectAsState()

            LiteAccountScreen(
                state = state,
                onUsername = viewModel::onUsername,
                onPassword = viewModel::onPassword,
                onSignIn = viewModel::signIn,
                onSignOut = viewModel::signOut,
                onSiteUrl = viewModel::onSiteUrl,
                onFileHost = viewModel::onFileHost,
                onSaveUrls = viewModel::saveUrls,
            )
        }

        entry<LiteDestination.Unavailable> {
            Unavailable()
        }
    }
}

@Composable
private fun Unavailable() {
    Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
        Text(
            text = "Not part of this build",
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = "This build only signs in, lists favourites and downloads files.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
