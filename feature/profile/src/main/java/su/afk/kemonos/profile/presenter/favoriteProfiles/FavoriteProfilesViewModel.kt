package su.afk.kemonos.profile.presenter.favoriteProfiles

import androidx.lifecycle.SavedStateHandle
import androidx.paging.cachedIn
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import su.afk.kemonos.creatorProfile.api.ICreatorProfileNavigator
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.slug
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.error.error.storage.RetryStorage
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.preferences.favoriteProfiles.IFavoriteProfilesFiltersUseCase
import su.afk.kemonos.preferences.site.ISelectedSiteUseCase
import su.afk.kemonos.preferences.site.setSiteAndAwait
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.profile.navigation.AuthDestination
import su.afk.kemonos.profile.api.domain.IGetFavoriteArtistsUseCase
import su.afk.kemonos.domain.models.favorites.FavoriteSortedType
import su.afk.kemonos.profile.domain.favorites.SyncLocalLikesUseCase
import su.afk.kemonos.profile.domain.favorites.creator.GetFavoriteArtistsPagingUseCase
import su.afk.kemonos.profile.domain.favorites.fresh.IFreshFavoriteArtistsUpdatesUseCase
import su.afk.kemonos.profile.presenter.favoriteProfiles.FavoriteProfilesState.*
import su.afk.kemonos.ui.presenter.baseViewModel.BaseViewModel
import su.afk.kemonos.ui.presenter.baseViewModel.getSerializableState
import su.afk.kemonos.ui.presenter.baseViewModel.setSerializableState
import su.afk.kemonos.pikpak.api.BulkDownloadEntry
import su.afk.kemonos.ui.components.creator.creatorDownloadStateOf
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.creatorProfile.api.ICreatorSyncStatus
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer

@HiltViewModel(assistedFactory = FavoriteProfilesViewModel.Factory::class)
internal class FavoriteProfilesViewModel @AssistedInject constructor(
    /**
     * Ключ экрана. null — корень вкладки «Избранное»: у неё своего сайта нет,
     * и берётся тот, что выбран в настройках по умолчанию.
     */
    @Assisted private val dest: AuthDestination.FavoriteProfiles?,
    private val getFavoriteArtistsUseCase: IGetFavoriteArtistsUseCase,
    private val syncLocalLikesUseCase: SyncLocalLikesUseCase,
    private val getFavoriteArtistsPagingUseCase: GetFavoriteArtistsPagingUseCase,
    private val selectedSiteUseCase: ISelectedSiteUseCase,
    private val favoriteProfilesFiltersUseCase: IFavoriteProfilesFiltersUseCase,
    private val navManager: NavigationManager,
    private val creatorProfileNavigator: ICreatorProfileNavigator,
    private val uiSetting: IUiSettingsReader,
    private val freshUpdatesUseCase: IFreshFavoriteArtistsUpdatesUseCase,
    savedStateHandle: SavedStateHandle,
    private val bulkDownloadQueue: IBulkDownloadQueue,
    private val syncStatus: ICreatorSyncStatus,
    private val pikPakEnqueuer: IPikPakTransferEnqueuer,
    override val errorHandler: IErrorHandlerUseCase,
    override val retryStorage: RetryStorage,
) : BaseViewModel<State, Event, Effect>(savedStateHandle) {

    @AssistedFactory
    interface Factory {
        fun create(dest: AuthDestination.FavoriteProfiles?): FavoriteProfilesViewModel
    }

    /**
     * Сохранённый стейт, снятый до первой записи.
     *
     * [setState] тут же кладёт стейт в savedStateHandle, поэтому спрашивать
     * «а был ли сохранённый?» позже нельзя: к тому моменту он есть всегда, и
     * экран восстанавливает сайт по умолчанию вместо выбранного. Порядок
     * вызовов в init на это больше не влияет.
     */
    private val restoredState =
        savedStateHandle.getSerializableState<FavoriteProfilesPersistedState>(KEY_STATE)

    private val searchQueryFlow = MutableStateFlow(currentState.searchQuery)
    private var observeJob: Job? = null

    /**
     * Наличие стрелки «назад» задаётся здесь, а не через setState в init.
     *
     * Любой setState сразу пишет стейт в savedStateHandle, а [loadSelectedSite] по
     * его наличию решает, восстанавливать ли сайт из сохранённого. Запись до
     * загрузки выдавала бы за «сохранённый» ещё пустой стейт с дефолтным сайтом.
     */
    override fun createInitialState(): State =
        (savedStateHandle.getSerializableState<FavoriteProfilesPersistedState>(KEY_STATE)?.toState()
            ?: State())
            .copy(showBack = navManager.canGoBack)

    override fun saveToSavedState(state: State) {
        savedStateHandle.setSerializableState(KEY_STATE, state.toPersistedState())
    }

    init {

        loadSelectedSite()
        observeUiSetting()

        observeSyncStatuses()
    }

    override fun onEvent(event: Event) {
        when (event) {
            Event.Back -> navManager.back()

            is Event.QueryChanged -> {
                setState { copy(searchQuery = event.value) }
                searchQueryFlow.value = event.value
            }

            is Event.ServiceSelected -> {
                setState { copy(selectedService = event.value) }
                requestPaging()
            }

            is Event.SortSelected -> {
                setState { copy(sortedType = event.value) }
                saveSortedType(event.value)
                requestPaging()
            }

            Event.ToggleSortOrder -> {
                val newSortAscending = !currentState.sortAscending
                setState { copy(sortAscending = newSortAscending) }
                saveSortAscending(newSortAscending)
                requestPaging()
            }

            Event.Refresh -> load(refresh = true)
            Event.Retry -> load(refresh = true)

            is Event.CreatorClicked -> onCreatorClick(event.creator)
            is Event.CreatorLongPressed ->
                reserveBulkDownload(event.creator, fromScratch = event.fromScratch)
            Event.ReserveAllPending -> reserveAllPending()
        }
    }

    /** Подписка на UI-настройки (вид карточек, формат даты и т.д.). */
    private fun observeUiSetting() {
        uiSetting.prefs
            .distinctUntilChanged()
            .onEach { model -> setState { copy(uiSettingModel = model) } }
            .launchIn(viewModelScope)
    }

    /** Запускает observe-пайплайн поиска только один раз за lifecycle VM. */
    private fun startObserveSearch() {
        if (observeJob != null) return

        observeJob = observeSearch()
    }

    @OptIn(FlowPreview::class)
    /** Debounce + trim + distinct для поиска, после чего пересоздаем paging flow. */
    private fun observeSearch(): Job {
        return searchQueryFlow
            .debounce(500L)
            .map { it.trim() }
            .distinctUntilChanged()
            .onEach { q ->
                setState { copy(searchQuery = q) }
                requestPaging()
            }
            .launchIn(viewModelScope)
    }

    /**
     * Инициализирует сайт/фильтры и запускает первичный refresh+paging.
     * Если сайт не передали через навигацию, используем defaultSite из настроек.
     */
    private fun loadSelectedSite() = viewModelScope.launch {
        val restored = restoredState
        val hasRestoredState = restored != null

        val site = if (restored != null) {
            restored.selectedSite
        } else {
            dest?.site ?: uiSetting.prefs.first().effectiveDefaultSite
        }

        selectedSiteUseCase.setSiteAndAwait(site)

        val savedFilters = favoriteProfilesFiltersUseCase.read(site)
        val restoredSortType = runCatching {
            enumValueOf<FavoriteSortedType>(savedFilters.sortedTypeName)
        }.getOrDefault(FavoriteSortedType.NewPostsDate)
        setState {
            copy(
                selectedSite = site,
                selectedService = currentState.selectedService,
                searchQuery = currentState.searchQuery,
                sortedType = if (hasRestoredState) currentState.sortedType else restoredSortType,
                sortAscending = if (hasRestoredState) currentState.sortAscending else savedFilters.sortAscending,
                freshSet = freshUpdatesUseCase.get(site),
            )
        }

        // 1) сначала обновляем БД сетью (если нужно)
        load(refresh = false)

        // 2) затем включаем дебаунс и пейджинг из БД
        startObserveSearch()
        requestPaging()
    }

    /** Пересоздает Flow пейджинга из локального Room с текущими фильтрами/sort. */
    private fun requestPaging() {
        val s = currentState.selectedService
        val q = currentState.searchQuery
        val sort = currentState.sortedType
        val asc = currentState.sortAscending
        val site = currentState.selectedSite

        setState {
            copy(
                artistsPaged = getFavoriteArtistsPagingUseCase(
                    site = site,
                    service = s,
                    query = q,
                    sort = sort,
                    ascending = asc
                ).cachedIn(viewModelScope)
            )
        }
    }

    /** Обновляет кэш из сети и синхронизирует UI-метаданные (services + freshSet). */
    private fun load(refresh: Boolean) = viewModelScope.launch {
        if (currentState.loading || currentState.refreshing) return@launch

        setState { copy(loading = !refresh, refreshing = refresh) }

        runCatching { syncLocalLikesUseCase(currentState.selectedSite) }

        runCatching {
            // это то, что реально кладёт в БД
            getFavoriteArtistsUseCase(site = currentState.selectedSite, checkDifferent = false, refresh = refresh)
        }.onFailure { t ->
            errorHandler.parse(t)
        }

        // список сервисов (distinct) удобно держать в state
        val services = runCatching {
            getFavoriteArtistsPagingUseCase.getDistinctServices(currentState.selectedSite)
        }.getOrDefault(emptyList())

        setState {
            copy(
                services = listOf("Services") + services,
                freshSet = freshUpdatesUseCase.get(currentState.selectedSite),
                loading = false,
                refreshing = false
            )
        }
    }

    private fun saveSortedType(value: FavoriteSortedType) = viewModelScope.launch {
        favoriteProfilesFiltersUseCase.setSortedTypeName(currentState.selectedSite, value.name)
    }

    private fun saveSortAscending(value: Boolean) = viewModelScope.launch {
        favoriteProfilesFiltersUseCase.setSortAscending(currentState.selectedSite, value)
    }

    override fun onRetry() {
        onEvent(Event.Retry)
    }

    private fun onCreatorClick(creator: FavoriteArtist) = viewModelScope.launch {
        navManager.navigate(
            creatorProfileNavigator.getCreatorProfileDest(
                service = creator.service,
                id = creator.id,
            )
        )
    }

    private companion object {
        const val KEY_STATE = "favorite_profiles_state"
    }

    /**
     * Заявляет авторов, у которых есть незагруженное, — порцией.
     *
     * Список берётся из базы, а не из выданной странице порции: постранично
     * пользователь дошёл бы до конца за десятки прокруток.
     */
    private fun reserveAllPending() {
        viewModelScope.launch {
            val flat = runCatching { pikPakEnqueuer.isZipFlat() }.getOrDefault(true)
            val statuses = currentState.syncStatuses

            val pending = runCatching { getFavoriteArtistsUseCase(site = currentState.selectedSite) }.getOrDefault(emptyList())
                .filter { artist ->
                    val downloadedAt = statuses[
                        ICreatorSyncStatus.keyOf(artist.service, artist.id)
                    ]?.downloadedAtMs

                    creatorDownloadStateOf(downloadedAt, artist.updated).pending
                }

            var added = 0
            pending.forEach { artist ->
                val reserved = bulkDownloadQueue.reserve(
                    entry = BulkDownloadEntry(
                        key = ICreatorSyncStatus.keyOf(artist.service, artist.id),
                        service = artist.service,
                        creatorId = artist.id,
                        creatorName = artist.name,
                    ),
                    zipFlat = flat,
                )
                if (reserved) added++
            }

            android.util.Log.i(
                "KemonosBulk",
                "reserve pending: candidates=${pending.size} added=$added " +
                    "remaining=${(pending.size - added).coerceAtLeast(0)}",
            )
        }
    }

    /**
     * Долгое нажатие на авторе ставит его в очередь массовой загрузки.
     *
     * Раскладка архивов берётся из настроек: спрашивать её на списке негде,
     * а пользователь уже выбрал её при первой загрузке.
     */
    private fun reserveBulkDownload(creator: FavoriteArtist, fromScratch: Boolean = false) {
        viewModelScope.launch {
            val flat = runCatching { pikPakEnqueuer.isZipFlat() }.getOrDefault(true)

            /** Записи снимаются до постановки: обход не должен успеть их прочесть. */
            if (fromScratch) {
                runCatching {
                    pikPakEnqueuer.forgetCreatorUploads(
                        siteSlug = currentState.selectedSite.slug,
                        service = creator.service,
                        creatorName = creator.name,
                    )
                }
            }

            val reserved = bulkDownloadQueue.reserve(
                entry = BulkDownloadEntry(
                    key = "${creator.service}:${creator.id}",
                    service = creator.service,
                    creatorId = creator.id,
                    creatorName = creator.name,
                ),
                zipFlat = flat,
            )

            android.util.Log.i(
                "KemonosBulk",
                "long-press reserve ${creator.service}:${creator.id} added=$reserved",
            )
        }
    }


    /**
     * История массовых загрузок.
     *
     * Читается из локальной записи, а не из облака: списку нужно лишь знать,
     * качали ли автора и когда, а не что именно там лежит.
     */
    private fun observeSyncStatuses() {
        syncStatus.statuses
            .onEach { statuses -> setState { copy(syncStatuses = statuses) } }
            .launchIn(viewModelScope)
    }

}
