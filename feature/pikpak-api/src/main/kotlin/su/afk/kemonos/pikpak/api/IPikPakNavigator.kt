package su.afk.kemonos.pikpak.api

import androidx.navigation3.runtime.NavKey

interface IPikPakNavigator {
    /** Экран аккаунта PikPak и очереди переносов. */
    fun getPikPakDest(): NavKey
}
