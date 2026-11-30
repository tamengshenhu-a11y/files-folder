package su.afk.kemonos.storage.api.repository.favorites.artist

import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.domain.models.favorites.FavoriteSortedType

interface IStoreFavoriteArtistsRepository {
    /** Срабатывает на любую запись в таблицу избранных авторов. */
    fun observeChanges(site: SelectedSite): Flow<Unit>

    suspend fun page(
        site: SelectedSite,
        service: String,
        query: String,
        sort: FavoriteSortedType,
        ascending: Boolean,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtist>

    suspend fun getDistinctServices(site: SelectedSite): List<String>

    suspend fun getAll(site: SelectedSite): List<FavoriteArtist>
    suspend fun replaceAll(site: SelectedSite, items: List<FavoriteArtist>)
    suspend fun remove(site: SelectedSite, service: String, id: String)
    suspend fun clear(site: SelectedSite)
    suspend fun isCacheFresh(site: SelectedSite): Boolean
    suspend fun exists(site: SelectedSite, service: String, creatorId: String): Boolean
}