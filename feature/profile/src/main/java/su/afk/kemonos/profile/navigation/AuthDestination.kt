package su.afk.kemonos.profile.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import su.afk.kemonos.domain.SelectedSite

internal object AuthDestination {
    @Serializable
    data object Profile : NavKey

    @Serializable
    data class Login(val site: SelectedSite) : NavKey

    @Serializable
    data class Register(val site: SelectedSite) : NavKey

    @Serializable
    data class FavoriteProfiles(val site: SelectedSite) : NavKey

    /**
     * Тот же экран избранных авторов, но как корень вкладки.
     *
     * Ключ обязан отличаться от [FavoriteProfiles]: back stack вкладки и стек
     * профиля живут одновременно, а entry навигации адресуются именно ключом —
     * один и тот же объект в двух стеках означал бы общий ViewModelStore и,
     * как следствие, общий (то есть чужой) стейт экрана.
     */
    @Serializable
    data object FavoritesTab : NavKey

    @Serializable
    data class FavoritePosts(val site: SelectedSite) : NavKey

    @Serializable
    data object AuthorsBlacklist : NavKey

    @Serializable
    data object Faq : NavKey

    @Serializable
    data object ImportResult : NavKey
}
