package su.afk.kemonos.pawchive.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.navigation.tab.BottomTab
import su.afk.kemonos.pawchive.PawDestination
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawDownloadScheduler
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.profile.api.domain.IGetFavoriteArtistsUseCase
import su.afk.kemonos.auth.domain.repository.AuthRepository
import javax.inject.Inject

data class CreatorsState(
    val signedIn: Boolean = false,
    val loading: Boolean = false,
    val creators: List<FavoriteArtist> = emptyList(),
    val sort: CreatorSort = CreatorSort.UPDATED_NEWEST,
    val error: String? = null,
    val message: String? = null,
    val defaultKinds: Set<PawFileKind> = PawFileKind.ALL,
    /** Что предложить в выборе типов: Drive — только в сборке, которая его качает. */
    val kindChoices: List<PawFileKind> = PawFileKind.choices(driveSupported = false),
    /** Уровень «автор» ([su.afk.kemonos.pawchive.levels.PawLevelStore]); null — в сборке уровней нет. */
    val level: su.afk.kemonos.pawchive.levels.PawLevelUi? = null,
)

@HiltViewModel
class CreatorsViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val favorites: IGetFavoriteArtistsUseCase,
    private val scheduler: PawDownloadScheduler,
    private val navigationManager: NavigationManager,
    private val sortStore: PawCreatorSortStore,
    private val settings: PawSettingsStore,
    drive: su.afk.kemonos.pawchive.drive.PawDriveDownloads,
    private val levels: su.afk.kemonos.pawchive.levels.PawLevelStore,
) : ViewModel() {

    private val _state = MutableStateFlow(
        CreatorsState(sort = sortStore.read(), kindChoices = PawFileKind.choices(drive.supported)),
    )
    val state: StateFlow<CreatorsState> = _state.asStateFlow()

    private var fetching = false
    private var loaded: List<FavoriteArtist> = emptyList()

    private var primed = false

    init {
        if (levels.enabled) {
            viewModelScope.launch {
                levels.settings.collect {
                    _state.update { it.copy(level = levelUi(), creators = arrange(loaded)) }
                }
            }
        }
        viewModelScope.launch {
            settings.local.collect { prefs ->
                _state.update { it.copy(defaultKinds = prefs.defaultKinds) }
            }
        }
        viewModelScope.launch {
            auth.authState.collect { authState ->
                val signedIn = authState.forSite(PawSite.SITE).isAuthorized
                _state.update { it.copy(signedIn = signedIn) }
                if (signedIn) {
                    if (!primed) {
                        primed = true
                        load(refresh = false)
                    }
                } else {
                    primed = false
                    loaded = emptyList()
                    _state.update { it.copy(creators = emptyList(), loading = false, error = null) }
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch { load(refresh = true) }
    }

    fun onSort(sort: CreatorSort) {
        sortStore.write(sort)
        _state.update { it.copy(sort = sort, creators = sortCreators(loaded, sort)) }
    }

    fun onLevelPick(key: su.afk.kemonos.pawchive.levels.PawSortKey) =
        levels.update(su.afk.kemonos.pawchive.levels.PawLevel.CREATOR) { it.pick(key) }

    fun onLevelQuery(query: String) =
        levels.update(su.afk.kemonos.pawchive.levels.PawLevel.CREATOR) { it.copy(query = query) }

    fun onLevelApplyBelow() = levels.applyBelow(su.afk.kemonos.pawchive.levels.PawLevel.CREATOR)

    fun onLevelReset() = levels.reset(su.afk.kemonos.pawchive.levels.PawLevel.CREATOR)

    private fun levelUi(): su.afk.kemonos.pawchive.levels.PawLevelUi {
        val level = su.afk.kemonos.pawchive.levels.PawLevel.CREATOR
        return su.afk.kemonos.pawchive.levels.PawLevelUi(
            level = level,
            label = levels.label(level),
            setting = levels[level],
            lowerLabels = level.below().map(levels::label),
        )
    }

    /** По уровню, если он есть, иначе по прежней сортировке. */
    private fun arrange(creators: List<FavoriteArtist>): List<FavoriteArtist> =
        if (levels.enabled) {
            su.afk.kemonos.pawchive.levels.sortCreators(creators, levels[su.afk.kemonos.pawchive.levels.PawLevel.CREATOR])
        } else {
            sortCreators(creators, _state.value.sort)
        }

    fun openAccount() {
        navigationManager.switchTab(BottomTab.PROFILE)
    }

    fun openCreator(creator: FavoriteArtist) {
        navigationManager.navigate(
            PawDestination.Posts(
                service = creator.service,
                creatorId = creator.id,
                creatorName = creator.name,
            )
        )
    }

    fun downloadCreator(creator: FavoriteArtist, kinds: Set<PawFileKind>) {
        scheduler.enqueue(
            PawDownloadRequest(
                service = creator.service,
                creatorId = creator.id,
                creatorName = creator.name.ifBlank { creator.id },
                postId = null,
                kinds = kinds,
            )
        )
        _state.update { it.copy(message = STARTED) }
    }

    private suspend fun load(refresh: Boolean) {
        if (!_state.value.signedIn || fetching) return
        fetching = true
        _state.update { it.copy(loading = true, error = null) }
        try {
            val creators = favorites(site = PawSite.SITE, refresh = refresh)
            loaded = creators
            _state.update { it.copy(loading = false, creators = arrange(creators)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _state.update { it.copy(loading = false, error = error.message ?: "failed") }
        } finally {
            fetching = false
        }
    }

    private companion object {
        const val STARTED = "started"
    }
}
