package su.afk.kemonos.profile.presenter.favoriteProfiles

import su.afk.kemonos.creatorProfile.api.CreatorSyncStatus
import androidx.paging.PagingData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.preferences.ui.UiSettingModel
import su.afk.kemonos.domain.models.favorites.FavoriteSortedType
import su.afk.kemonos.domain.models.favorites.FreshFavoriteArtistKey
import su.afk.kemonos.ui.presenter.baseViewModel.UiEffect
import su.afk.kemonos.ui.presenter.baseViewModel.UiEvent
import su.afk.kemonos.ui.presenter.baseViewModel.UiState

internal class FavoriteProfilesState {
    data class State(
        val loading: Boolean = false,
        /** Сетевое обновление кэша (ensureFresh / refresh). */
        val refreshing: Boolean = false,

        val services: List<String> = listOf("Services"),
        val selectedService: String = "Services",

        val searchQuery: String = "",

        val sortedType: FavoriteSortedType = FavoriteSortedType.NewPostsDate,
        val sortAscending: Boolean = false,

        /** Пейджинг-результаты из БД. */
        val artistsPaged: Flow<PagingData<FavoriteArtist>> = emptyFlow(),
        val freshSet: Set<FreshFavoriteArtistKey> = emptySet(),

        val selectedSite: SelectedSite = SelectedSite.K,
        val uiSettingModel: UiSettingModel = UiSettingModel(),
        /** Когда каждого автора выгружали целиком; ключ — `service:id`. */
        val syncStatuses: Map<String, CreatorSyncStatus> = emptyMap(),

        /**
         * Экран открыт из профиля, а не как корень вкладки «Избранное».
         * В корне возвращаться некуда, и стрелка была бы пустой кнопкой.
         */
        val showBack: Boolean = true,
    ) : UiState

    sealed interface Event : UiEvent {
        data object Back : Event

        data class QueryChanged(val value: String) : Event
        data class ServiceSelected(val value: String) : Event
        data class SortSelected(val value: FavoriteSortedType) : Event
        data object ToggleSortOrder : Event

        data object Refresh : Event
        data object Retry : Event

        data class CreatorClicked(val creator: FavoriteArtist) : Event
        /** @param fromScratch не доверять записям о выгруженном. */
        data class CreatorLongPressed(
            val creator: FavoriteArtist,
            val fromScratch: Boolean = false,
        ) : Event

        /** Заявить всех авторов, у которых ещё есть незагруженное. */
        data object ReserveAllPending : Event
    }

    sealed interface Effect : UiEffect
}

@Serializable
internal data class FavoriteProfilesPersistedState(
    val selectedService: String = "Services",
    val searchQuery: String = "",
    val sortedType: FavoriteSortedType = FavoriteSortedType.NewPostsDate,
    val sortAscending: Boolean = false,
    val selectedSite: SelectedSite = SelectedSite.K,
)

internal fun FavoriteProfilesPersistedState.toState(): FavoriteProfilesState.State =
    FavoriteProfilesState.State(
        selectedService = selectedService,
        searchQuery = searchQuery,
        sortedType = sortedType,
        sortAscending = sortAscending,
        selectedSite = selectedSite,
    )

internal fun FavoriteProfilesState.State.toPersistedState(): FavoriteProfilesPersistedState =
    FavoriteProfilesPersistedState(
        selectedService = selectedService,
        searchQuery = searchQuery,
        sortedType = sortedType,
        sortAscending = sortAscending,
        selectedSite = selectedSite,
    )
