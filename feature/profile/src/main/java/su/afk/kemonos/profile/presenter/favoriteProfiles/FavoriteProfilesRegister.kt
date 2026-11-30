package su.afk.kemonos.profile.presenter.favoriteProfiles

import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import jakarta.inject.Inject
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.profile.navigation.AuthDestination
import androidx.compose.runtime.Composable
import su.afk.kemonos.ui.presenter.baseViewModel.ScreenNavigator

/** @param dest null — корень вкладки: сайт берётся из настроек. */
@Composable
private fun FavoriteProfilesEntry(dest: AuthDestination.FavoriteProfiles?) {
    val viewModel = hiltViewModel<FavoriteProfilesViewModel, FavoriteProfilesViewModel.Factory>(
        creationCallback = { factory -> factory.create(dest) },
    )
    ScreenNavigator(viewModel) { state, _, onEventSent ->
        FavoriteProfilesScreen(
            state = state,
            onEvent = onEventSent,
        )
    }
}

class FavoriteProfilesRegister @Inject constructor() : NavRegistrar {
    override fun register(builder: EntryProviderScope<NavKey>, nav: NavigationManager) = with(builder) {
        entry<AuthDestination.FavoriteProfiles> { key ->
            FavoriteProfilesEntry(key)
        }

        /** Корень вкладки: тот же экран, но со своим ключом и своим ViewModel. */
        entry<AuthDestination.FavoritesTab> {
            FavoriteProfilesEntry(dest = null)
        }
    }
}
