package su.afk.kemonos.pikpak.navigation

import androidx.navigation3.runtime.NavKey
import su.afk.kemonos.pikpak.api.IPikPakNavigator
import javax.inject.Inject

class PikPakNavigator @Inject constructor() : IPikPakNavigator {
    override fun getPikPakDest(): NavKey = PikPakDestination.PikPak
}
