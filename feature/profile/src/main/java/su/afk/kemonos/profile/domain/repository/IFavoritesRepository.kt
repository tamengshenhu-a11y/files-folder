package su.afk.kemonos.profile.domain.repository

import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.domain.models.favorites.FavoriteSortedType

internal interface IFavoritesRepository {
    /**
     * Срабатывает, когда список избранных авторов переписали.
     *
     * Постраничная выдача идёт по OFFSET и переживает это плохо: обновление
     * заменяет таблицу целиком, и страницы, выданные до и после, перекрываются.
     */
    fun observeFavoriteArtistsChanges(site: SelectedSite): Flow<Unit>

    suspend fun pageFavoriteArtists(
        site: SelectedSite,
        service: String,
        query: String,
        sort: FavoriteSortedType,
        ascending: Boolean,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtist>

    suspend fun getDistinctServices(site: SelectedSite): List<String>

    suspend fun pageFavoritePosts(
        site: SelectedSite,
        query: String?,
        groupByAuthor: Boolean,
        limit: Int,
        offset: Int,
    ): List<PostDomain>

    suspend fun getFavoriteArtists(
        site: SelectedSite,
        getOldCache: Boolean,
        forceRefresh: Boolean = false,
    ): List<FavoriteArtist>

    suspend fun getFavoritePosts(site: SelectedSite, refresh: Boolean): List<PostDomain>
    suspend fun refreshFavoriteArtists(site: SelectedSite): List<FavoriteArtist>

    /** Отправляет ранее лайкнутые без авторизации посты на сервер после логина. */
    suspend fun syncLocalLikes(site: SelectedSite)
}
