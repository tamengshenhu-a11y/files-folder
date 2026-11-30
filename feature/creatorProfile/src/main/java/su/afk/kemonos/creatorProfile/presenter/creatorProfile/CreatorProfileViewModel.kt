package su.afk.kemonos.creatorProfile.presenter.creatorProfile

import androidx.lifecycle.SavedStateHandle
import androidx.paging.cachedIn
import androidx.paging.filter
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import su.afk.kemonos.creatorProfile.api.IGetProfileUseCase
import su.afk.kemonos.creatorProfile.api.domain.models.profileCommunity.CommunityChannel
import su.afk.kemonos.creatorProfile.domain.paging.GetProfilePostsPagingUseCase
import su.afk.kemonos.pikpak.api.BulkDownloadEntry
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.download.api.IDownloadQueueControl
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.creatorProfile.navigation.CreatorDestination
import su.afk.kemonos.creatorProfile.presenter.creatorProfile.CreatorProfileState.*
import su.afk.kemonos.creatorProfile.presenter.creatorProfile.delegates.LikeDelegate
import su.afk.kemonos.creatorProfile.presenter.creatorProfile.delegates.LoadingTabsContent
import su.afk.kemonos.creatorProfile.presenter.creatorProfile.delegates.NavigationDelegate
import su.afk.kemonos.creatorProfile.presenter.creatorProfile.model.ProfileTab
import su.afk.kemonos.creatorProfile.presenter.creatorProfile.model.ProfileTab.Companion.toCreatorProfileTabKey
import su.afk.kemonos.domain.models.Profile
import su.afk.kemonos.domain.models.Tag
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.error.error.storage.RetryStorage
import su.afk.kemonos.error.error.toFavoriteToastBar
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.preferences.GetRootUrlUseCase
import su.afk.kemonos.preferences.IGetCurrentSiteRootUrlUseCase
import su.afk.kemonos.creatorProfile.domain.useCase.InvalidateProfilePostsCacheUseCase
import su.afk.kemonos.creatorProfile.domain.useCase.ObserveAuthorBlacklistedUseCase
import su.afk.kemonos.creatorProfile.domain.useCase.SetAuthorBlacklistedUseCase
import su.afk.kemonos.preferences.ui.CreatorProfileTabKey
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.ui.components.posts.filter.matchesMediaFilter
import su.afk.kemonos.ui.presenter.baseViewModel.BaseViewModel
import su.afk.kemonos.ui.presenter.baseViewModel.getSerializableState
import su.afk.kemonos.ui.presenter.baseViewModel.setSerializableState
import su.afk.kemonos.ui.shared.ShareLinkBuilder
import su.afk.kemonos.ui.shared.model.ShareTarget

internal class CreatorProfileViewModel @AssistedInject constructor(
    @Assisted private val dest: CreatorDestination.CreatorProfile,
    private val getProfileUseCase: IGetProfileUseCase,
    private val getRootUrlUseCase: GetRootUrlUseCase,
    private val getCurrentSiteRootUrlUseCase: IGetCurrentSiteRootUrlUseCase,
    private val likeDelegate: LikeDelegate,
    private val navigationDelegate: NavigationDelegate,
    private val loadingTabsContent: LoadingTabsContent,
    private val getProfilePostsPagingUseCase: GetProfilePostsPagingUseCase,
    private val bulkDownloadQueue: IBulkDownloadQueue,
    private val downloadQueueControl: IDownloadQueueControl,
    private val pikPakEnqueuer: IPikPakTransferEnqueuer,
    private val bulkProgress: IBulkDownloadProgress,
    private val navManager: NavigationManager,
    private val invalidateProfilePostsCache: InvalidateProfilePostsCacheUseCase,
    private val observeAuthorBlacklisted: ObserveAuthorBlacklistedUseCase,
    private val setAuthorBlacklisted: SetAuthorBlacklistedUseCase,
    private val uiSetting: IUiSettingsReader,
    @Assisted savedStateHandle: SavedStateHandle,
    override val errorHandler: IErrorHandlerUseCase,
    override val retryStorage: RetryStorage,
) : BaseViewModel<State, Event, Effect>(savedStateHandle) {

    private var searchJob: Job? = null
    private var observeBlacklistJob: Job? = null

    override fun createInitialState(): State =
        (savedStateHandle.getSerializableState<CreatorProfilePersistedState>(KEY_STATE)
            ?: CreatorProfilePersistedState.fromDest(dest))
            .toState()

    override fun onEvent(event: Event) {
        when (event) {
            Event.Retry -> onRetry()
            Event.PullRefresh -> onPullRefresh()

            Event.Back -> navManager.back()
            Event.CopyProfileLink -> copyProfileLink()
            is Event.OpenCreatorPlatformLink -> setEffect(Effect.OpenUrl(event.url))

            is Event.OpenImage -> navigationDelegate.navigateToOpenImage(event.url)
            is Event.OpenLinkProfile -> navigationDelegate.navigateToLinkProfile(event.link)
            is Event.OpenPost -> viewModelScope.launch { navigationDelegate.navigateToPost(event.post) }

            is Event.TabChanged -> setState { copy(selectedTab = event.tab) }
            is Event.OpenCommunityChannel -> openCommunityChannel(event.channel)
            is Event.TagClicked -> clickTag(event.tag)
            Event.ClearTag -> clearTag()

            Event.ToggleSearch -> setState { copy(isSearchVisible = !currentState.isSearchVisible) }
            Event.CloseSearch -> closeSearch()
            is Event.SearchTextChanged -> setSearchText(event.text)

            Event.ToggleHasVideo -> toggleHasVideo()
            Event.ToggleHasAttachments -> toggleHasAttachments()
            Event.ToggleHasImages -> toggleHasImages()
            Event.ToggleBlacklist -> toggleBlacklist()
            Event.DownloadAllPosts -> downloadAllPosts()
            Event.StopAllDownloads -> stopAllDownloads()
            is Event.ConfirmBulkDownload -> confirmBulkDownload(event.zipFlat, event.tags)
            Event.DismissBulkDownloadDialog -> setState { copy(bulkDownloadDialogVisible = false) }
            Event.AbortBulkDownload -> abortBulkDownload()
            Event.AbortEverything -> abortEverything()

            Event.FavoriteClick -> onFavoriteClick()
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(
            dest: CreatorDestination.CreatorProfile,
            savedStateHandle: SavedStateHandle,
        ): CreatorProfileViewModel
    }

    override fun saveToSavedState(state: State) {
        savedStateHandle.setSerializableState(KEY_STATE, state.toPersistedState())
    }

    override fun onRetry() {
        loadAll()
    }

    /** UI настройки */
    private fun observeUiSetting() {
        uiSetting.prefs.distinctUntilChanged()
            .onEach { model ->
                setState { copy(uiSettingModel = model) }
            }
            .launchIn(viewModelScope)
    }

    init {
        observeUiSetting()
        observeActiveDownloads()
        observeBulkQueue()

        if (!isDiscordProfile(currentState.service)) {
            observeBlacklist()
            loadAll()
        }
    }

    private fun loadAll() {
        viewModelScope.launch {
            loadAllInternal()
        }
    }

    private suspend fun loadAllInternal() = coroutineScope {
        setState { copy(loading = true) }
        try {
            val profileDeferred = async {
                getProfileUseCase(currentState.service, currentState.id)
            }
            val tabsDeferred = async { setTabsToProfile(profileDeferred) }
            val favorite = async { isCreatorFavorite() }
            loadProfileAndPosts()

            val profile = profileDeferred.await()
            applyProfileInfo(profile)

            awaitAll(tabsDeferred, favorite)
        } finally {
            setState { copy(loading = false) }
        }
    }

    /** Если профиль из дискорда — открываем браузер */
    private fun isDiscordProfile(service: String): Boolean {
        if (service != "discord") return false

        val baseUrl = getRootUrlUseCase(SelectedSite.K)
        val url = "$baseUrl/$service/server/${currentState.id}"

        if (currentState.discordUrlOpened) return true

        setState { copy(isDiscordProfile = true, loading = false, discordUrlOpened = true) }
        setEffect(Effect.OpenUrl(url))

        return true
    }

    /** Получение информации о Профиле */
    private fun applyProfileInfo(profile: Profile?) {
        setState {
            copy(
                profile = profile,
                countDm = profile?.dmCount,
                countPost = profile?.postCount,
            )
        }
    }

    /** Загрузка постов на странице */
    private fun loadProfileAndPosts() {
        val pagingFlow = getProfilePostsPagingUseCase(
            service = currentState.service,
            id = currentState.id,
            tag = currentState.currentTag?.tag,
            search = currentState.searchText
        )
        val mediaFilter = currentState.mediaFilter

        setState {
            copy(
                profilePosts = if (mediaFilter.isActive) {
                    pagingFlow.map { page ->
                        page.filter { post -> post.matchesMediaFilter(mediaFilter) }
                    }.cachedIn(viewModelScope)
                } else {
                    pagingFlow.cachedIn(viewModelScope)
                }
            )
        }
    }

    /** Какие вкладки отображать */
    private suspend fun setTabsToProfile(profileDeferred: Deferred<Profile?>) = coroutineScope {
        val hiddenTabs = currentState.uiSettingModel.creatorProfileHiddenTabs
        fun isTabEnabled(tab: CreatorProfileTabKey): Boolean = tab !in hiddenTabs

        /** базовый набор табов */
        val tabs = mutableListOf(ProfileTab.POSTS)

        setState {
            val nextSelectedTab = if (selectedTab.toCreatorProfileTabKey() in hiddenTabs) {
                ProfileTab.POSTS
            } else {
                selectedTab
            }
            copy(
                showTabs = tabs,
                selectedTab = nextSelectedTab,
            )
        }

        val service = currentState.service
        val id = currentState.id

        val checks = listOf(
            TabCheckSpec(CreatorProfileTabKey.DMS) {
                loadingTabsContent.checkDms(
                    countDm = profileDeferred.await()?.dmCount,
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
            TabCheckSpec(CreatorProfileTabKey.FANCARD) {
                loadingTabsContent.checkFanCard(
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
            TabCheckSpec(CreatorProfileTabKey.ANNOUNCEMENTS) {
                loadingTabsContent.checkAnnouncements(
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
            TabCheckSpec(CreatorProfileTabKey.TAGS) {
                loadingTabsContent.checkTags(
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
            TabCheckSpec(CreatorProfileTabKey.LINKS) {
                loadingTabsContent.checkLinks(
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
            TabCheckSpec(CreatorProfileTabKey.SIMILAR) {
                loadingTabsContent.checkSimilar(
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
            TabCheckSpec(CreatorProfileTabKey.COMMUNITY) {
                loadingTabsContent.checkCommunity(
                    setState = ::setState,
                    service = service,
                    id = id
                )
            },
        )

        checks
            .asSequence()
            .filter { isTabEnabled(it.key) }
            .map { async { it.loader() } }
            .toList()
            .awaitAll()
    }

    private fun openCommunityChannel(channel: CommunityChannel) {
        navigationDelegate.navigateToCommunityChat(
            service = currentState.service,
            creatorId = currentState.id,
            channel = channel
        )
    }

    /** search on tag */
    fun clickTag(tag: Tag) = viewModelScope.launch {
        setState {
            copy(
                selectedTab = ProfileTab.POSTS,
                currentTag = tag,
                profilePosts = getProfilePostsPagingUseCase(
                    service = currentState.service,
                    id = currentState.id,
                    tag = tag.tag,
                    search = null
                ).cachedIn(viewModelScope),
            )
        }
    }

    /** Сброс выбранного тега с запросом постов и страниц */
    fun clearTag() {
        setState {
            copy(
                selectedTab = ProfileTab.POSTS,
                currentTag = null,
                profilePosts = getProfilePostsPagingUseCase(
                    service = currentState.service,
                    id = currentState.id,
                    tag = null,
                    search = null
                ).cachedIn(viewModelScope),
            )
        }
    }

    /** Поиск по тексту */
    fun setSearchText(text: String) {
        if (text == currentState.searchText) return
        setState { copy(searchText = text) }

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(1_500)
            loadProfileAndPosts()
        }
    }

    /** Скрыть поиск */
    fun closeSearch() {
        searchJob?.cancel()
        setState {
            copy(
                isSearchVisible = false,
                searchText = "",
                mediaFilter = mediaFilter.copy(
                    hasVideo = false,
                    hasAttachments = false,
                    hasImages = false,
                )
            )
        }

        viewModelScope.launch { loadProfileAndPosts() }
    }

    private fun toggleHasVideo() {
        setState {
            copy(mediaFilter = mediaFilter.copy(hasVideo = !mediaFilter.hasVideo))
        }
        viewModelScope.launch { loadProfileAndPosts() }
    }

    private fun toggleHasAttachments() {
        setState {
            copy(mediaFilter = mediaFilter.copy(hasAttachments = !mediaFilter.hasAttachments))
        }
        viewModelScope.launch { loadProfileAndPosts() }
    }

    private fun toggleHasImages() {
        setState {
            copy(mediaFilter = mediaFilter.copy(hasImages = !mediaFilter.hasImages))
        }
        viewModelScope.launch { loadProfileAndPosts() }
    }

    /** избранное */
    fun onFavoriteClick() = viewModelScope.launch {
        if (currentState.favoriteActionLoading) return@launch

        val wasFavorite = currentState.isFavorite
        setState { copy(favoriteActionLoading = true) }

        val result = likeDelegate.onFavoriteClick(
            isFavorite = currentState.isFavorite,
            profile = currentState.profile,
            service = currentState.service,
            id = currentState.id
        )
        result
            .onSuccess {
                setState { copy(isFavorite = !wasFavorite) }
            }
            .onFailure { t ->
                val errorMessage = errorHandler.parse(t).toFavoriteToastBar()
                setEffect(Effect.ShowToast(errorMessage))
            }
        setState { copy(favoriteActionLoading = false) }
    }

    /** проверит в избранном/локальных лайках ли автор (кнопка доступна всегда, авторизация не требуется) */
    private suspend fun isCreatorFavorite() {
        val favorite = likeDelegate.isCreatorFavorite(
            service = currentState.service,
            id = currentState.id
        )
        setState { copy(isFavorite = favorite, isFavoriteShowButton = true) }
    }

    fun onPullRefresh() = viewModelScope.launch {
        invalidateProfilePostsCache(
            service = currentState.service,
            id = currentState.id,
            search = currentState.searchText,
            tag = currentState.currentTag?.tag,
        )

        loadAllInternal()
    }

    /** Копирование в буфер */
    fun copyProfileLink() {
        val url = ShareLinkBuilder.build(
            ShareTarget.Profile(
                siteRoot = getCurrentSiteRootUrlUseCase(),
                service = currentState.service,
                userId = currentState.id
            )
        )
        setEffect(Effect.CopyPostLink(url))
    }

    private fun observeBlacklist() {
        observeBlacklistJob?.cancel()
        observeBlacklistJob = observeAuthorBlacklisted(
            service = currentState.service,
            creatorId = currentState.id
        )
            .onEach { inBlacklist ->
                setState { copy(isInBlacklist = inBlacklist) }
            }
            .launchIn(viewModelScope)
    }

    /**
     * Массовая загрузка всех постов автора.
     *
     * Сбор идёт по страницам ленты и может занять заметное время, поэтому
     * флаг в состоянии блокирует повторный запуск: два одинаковых обхода
     * ничего не добавят, а очередь удвоят.
     */
    /**
     * Спрашивает раскладку архивов и только потом запускает обход.
     *
     * После запуска передумать уже нельзя: часть постов распакуется по старому
     * ответу, и папка автора окажется смешанной.
     */
    private fun downloadAllPosts() {
        /**
         * Автор уже в очереди — это не повод отказывать.
         *
         * Повторное нажатие остаётся способом вернуть в работу то, что
         * пользователь остановил: подтверждение сначала снимает остановку, а
         * заявка на уже стоящего в очереди автора просто ничего не меняет.
         */
        val state = currentState
        if (state.service.isBlank() || state.id.isBlank()) return

        viewModelScope.launch {
            /** Настройка читается до setState: редьюсер состояния не suspend. */
            val flat = runCatching { pikPakEnqueuer.isZipFlat() }.getOrDefault(true)

            setState {
                copy(
                    bulkDownloadDialogVisible = true,
                    zipFlat = flat,
                )
            }
        }
    }

    /**
     * Ставит автора в очередь массовых загрузок.
     *
     * Раньше обход ленты жил в этом ViewModel и умирал вместе с экраном.
     * Теперь экран только заявляет автора: качает его очередь приложения,
     * и уход с экрана ничего не отменяет.
     */
    private fun confirmBulkDownload(zipFlat: Boolean, tags: List<String>) {
        val state = currentState
        if (state.service.isBlank() || state.id.isBlank()) return

        setState { copy(bulkDownloadDialogVisible = false, zipFlat = zipFlat) }

        viewModelScope.launch {
            /**
             * Сначала возвращаем то, что пользователь остановил: остановленные
             * файлы могли остаться от другого автора, и раньше они молча
             * отменяли новую загрузку.
             */
            val resumed = runCatching {
                downloadQueueControl.restartStopped() + pikPakEnqueuer.restartCanceled()
            }.getOrDefault(0)

            if (resumed > 0) setEffect(Effect.BulkDownloadResumed(resumed))

            val reserved = bulkDownloadQueue.reserve(
                entry = BulkDownloadEntry(
                    key = "${state.service}:${state.id}",
                    service = state.service,
                    creatorId = state.id,
                    creatorName = state.profile?.name.orEmpty(),
                    tags = tags,
                ),
                zipFlat = zipFlat,
            )

            android.util.Log.i(
                "KemonosBulk",
                "reserve service=${state.service} id=${state.id} added=$reserved " +
                    "resumed=$resumed tags=${tags.joinToString(",").ifEmpty { "all" }}",
            )

            setEffect(Effect.BulkDownloadReserved(alreadyQueued = !reserved))
        }
    }

    /** Остановить всё, что сейчас качается или выгружается. */
    private fun stopAllDownloads() {
        viewModelScope.launch {
            /** Заявленные авторы тоже ждут: иначе очередь тут же начнёт следующего. */
            bulkDownloadQueue.clear()

            runCatching {
                downloadQueueControl.stopAll()
                pikPakEnqueuer.cancelAll()
            }.onFailure { errorHandler.parse(it) }

            setEffect(Effect.BulkDownloadStopped)
        }
    }

    /** Прервать только сбор постов; уже поставленное продолжит качаться. */
    /**
     * Полный отказ от текущей работы.
     *
     * Снимает и подготовку постов — стадию, которую пофайловая остановка
     * не видит: без этого воркеры продолжают качать уже после «остановить всё».
     */
    private fun abortEverything() {
        viewModelScope.launch {
            /** Заявленные авторы тоже отменяются: иначе очередь тут же начнёт следующего. */
            bulkDownloadQueue.clear()

            runCatching {
                pikPakEnqueuer.abortAll()
                downloadQueueControl.abortAll()
            }.onFailure { errorHandler.parse(it) }

            bulkProgress.finish()

            setEffect(Effect.BulkDownloadAborted)
        }
    }

    /** Снимает с очереди только этого автора: чужие заявки не трогаем. */
    private fun abortBulkDownload() {
        val state = currentState
        bulkDownloadQueue.cancel("${state.service}:${state.id}")
    }

    /**
     * Кнопки остановки показываются, пока автор в очереди.
     *
     * Признак нельзя держать в состоянии экрана: очередь общая, и загрузка
     * этого автора идёт, даже когда экран был закрыт и открыт заново.
     */
    private fun observeBulkQueue() {
        bulkDownloadQueue.entries
            .onEach { queued ->
                val state = currentState
                val mine = queued.any { it.key == "${state.service}:${state.id}" }

                setState { copy(bulkDownloadInProgress = mine) }
            }
            .launchIn(viewModelScope)
    }

    private fun observeActiveDownloads() {
        combine(
            downloadQueueControl.observeActiveCount(),
            pikPakEnqueuer.observeActiveCount(),
        ) { downloads, transfers -> downloads + transfers }
            .distinctUntilChanged()
            .onEach { count -> setState { copy(activeDownloads = count) } }
            .launchIn(viewModelScope)
    }

    private fun toggleBlacklist() = viewModelScope.launch {
        val profile = currentState.profile ?: return@launch

        if (currentState.isInBlacklist) {
            setAuthorBlacklisted(
                service = profile.service,
                creatorId = profile.id,
                creatorName = profile.name,
                blacklisted = false,
            )
            setEffect(Effect.RemovedFromBlacklist)
            return@launch
        }

        setAuthorBlacklisted(
            service = profile.service,
            creatorId = profile.id,
            creatorName = profile.name,
            blacklisted = true,
        )
        setEffect(Effect.AddedToBlacklist)
    }

    companion object {
        private const val KEY_STATE = "creator_profile_state"

        private data class TabCheckSpec(
            val key: CreatorProfileTabKey,
            val loader: suspend () -> Unit,
        )
    }
}
