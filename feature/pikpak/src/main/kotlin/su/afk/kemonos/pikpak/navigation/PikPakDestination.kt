package su.afk.kemonos.pikpak.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

internal object PikPakDestination {
    @Serializable
    data object PikPak : NavKey
}
