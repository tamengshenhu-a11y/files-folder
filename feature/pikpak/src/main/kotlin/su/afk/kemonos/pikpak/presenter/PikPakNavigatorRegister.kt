package su.afk.kemonos.pikpak.presenter

import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import jakarta.inject.Inject
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pikpak.navigation.PikPakDestination
import su.afk.kemonos.ui.presenter.baseViewModel.ScreenNavigator

class PikPakNavigatorRegister @Inject constructor() : NavRegistrar {
    override fun register(builder: EntryProviderScope<NavKey>, nav: NavigationManager) = with(builder) {
        entry<PikPakDestination.PikPak> {
            val viewModel = hiltViewModel<PikPakViewModel>()
            ScreenNavigator(viewModel) { state, _, event ->
                PikPakScreen(
                    state = state,
                    onEvent = event,
                )
            }
        }
    }
}
