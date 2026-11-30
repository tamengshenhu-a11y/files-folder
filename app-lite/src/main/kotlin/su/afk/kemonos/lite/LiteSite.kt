package su.afk.kemonos.lite

import su.afk.kemonos.domain.SelectedSite

/**
 * Эта сборка работает с одним источником.
 *
 * Выбор источника в основном приложении есть везде — в избранном, в адресах,
 * в авторизации. Здесь выбирать не из чего, и вместо разветвлений по сайту
 * всюду стоит эта константа.
 */
object LiteSite {
    val SITE: SelectedSite = SelectedSite.P
}
