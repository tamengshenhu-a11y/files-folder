package su.afk.kemonos.pawchive.posts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.creatorPost.api.ICreatorPostNavigator
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pawchive.PawDestination
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawDownloadScheduler
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.PawPostHandoff
import su.afk.kemonos.pawchive.download.fileKeys
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.pawchive.settings.ThumbSize

data class PostsState(
    val creatorName: String = "",
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val endReached: Boolean = false,
    val posts: List<PostDomain> = emptyList(),
    val nextOffset: Int = 0,
    val error: String? = null,
    val message: String? = null,
    val thumb: ThumbSize = ThumbSize.SMALL,
    val defaultKinds: Set<PawFileKind> = PawFileKind.ALL,
    /** Что предложить в выборе типов: Drive — только в сборке, которая его качает. */
    val kindChoices: List<PawFileKind> = PawFileKind.choices(driveSupported = false),
    /** Режим выбора: касание отмечает пост, а не открывает его. */
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    /** Пост -> сколько скачано по видам файлов по умолчанию. Нет записи — ни скачанного, ни списанного. */
    val downloaded: Map<String, PostMark> = emptyMap(),
    /** Уровень «пост» ([su.afk.kemonos.pawchive.levels.PawLevelStore]); null — в сборке уровней нет. */
    val level: su.afk.kemonos.pawchive.levels.PawLevelUi? = null,
    /** Что показывает список: [posts] по настройке уровня, без неё — как есть. */
    val shown: List<PostDomain> = posts,
    /** Forgetting this creator's download records: the dialog's step; null while closed. */
    val forget: ForgetRecords? = null,
    /** Records just forgotten (shown under the list); null when nothing was. */
    val forgotten: Int? = null,
)

/** Steps of forgetting one creator's download records ([PostsViewModel.askForget]). */
sealed interface ForgetRecords {
    /** Reading every post of the creator, to know their files. */
    data object Counting : ForgetRecords

    /** [recorded] of the files of [posts] posts are recorded as downloaded. */
    data class Ready(val recorded: Int, val posts: Int) : ForgetRecords

    data class Failed(val reason: String) : ForgetRecords
}

/**
 * The record keys ([su.afk.kemonos.pawchive.download.FileIdentity]) of every
 * file of [posts], of any kind, with the Drive files found behind their links.
 */
internal fun creatorFileKeys(posts: List<PostDomain>, drive: (PostDomain) -> Set<String>): Set<String> =
    posts.flatMapTo(HashSet()) { su.afk.kemonos.pawchive.download.FileIdentity.keysOf(it) + drive(it) }

/** [PostsState.shown] заново: после новых постов или новой настройки. */
private fun PostsState.arranged(): PostsState =
    copy(shown = level?.let { su.afk.kemonos.pawchive.levels.arrangePosts(posts, it.setting) } ?: posts)

@HiltViewModel(assistedFactory = PostsViewModel.Factory::class)
class PostsViewModel @AssistedInject constructor(
    @Assisted private val dest: PawDestination.Posts,
    private val repository: PawPostsRepository,
    private val scheduler: PawDownloadScheduler,
    private val postNavigator: ICreatorPostNavigator,
    private val navigationManager: NavigationManager,
    private val handoff: PawPostHandoff,
    private val settings: PawSettingsStore,
    private val ledger: su.afk.kemonos.pawchive.download.PawFileLedger,
    drive: su.afk.kemonos.pawchive.drive.PawDriveDownloads,
    private val driveIndex: su.afk.kemonos.pawchive.drive.DriveFileIndex,
    private val unavailable: su.afk.kemonos.pawchive.download.PawUnavailableFiles,
    private val levels: su.afk.kemonos.pawchive.levels.PawLevelStore,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(dest: PawDestination.Posts): PostsViewModel
    }

    private val _state = MutableStateFlow(
        PostsState(creatorName = dest.creatorName, kindChoices = PawFileKind.choices(drive.supported)),
    )
    val state: StateFlow<PostsState> = _state.asStateFlow()

    private val gate = Mutex()

    /** Объявлено до init: init уже может запустить пересчёт. */
    private var markJob: Job? = null

    /** Файлы, которых у источника нет: в счёт поста не входят. */
    @Volatile
    private var goneKeys: Set<String> = emptySet()

    init {
        if (levels.enabled) {
            viewModelScope.launch {
                levels.settings.collect {
                    val level = su.afk.kemonos.pawchive.levels.PawLevel.POST
                    val ui = su.afk.kemonos.pawchive.levels.PawLevelUi(
                        level = level,
                        label = levels.label(level),
                        setting = levels[level],
                        lowerLabels = level.below().map(levels::label),
                    )
                    _state.update { it.copy(level = ui).arranged() }
                }
            }
        }
        viewModelScope.launch {
            settings.local.collect { prefs ->
                _state.update { it.copy(thumb = prefs.thumb, defaultKinds = prefs.defaultKinds) }
                markDownloaded()
            }
        }
        viewModelScope.launch { fetch(reset = true) }
        viewModelScope.launch {
            /** Журнал читается с диска при первом обращении: не на главном потоке. */
            withContext(Dispatchers.IO) { ledger.size() }
            ledger.count.collect { markDownloaded() }
        }
        /** Очередь разобрала ссылки Drive: у постов прибавились файлы. */
        viewModelScope.launch { driveIndex.version.collect { markDownloaded() } }
        /** Очередь узнала, что файла у источника нет: пост, где он был последним, становится скачанным. */
        viewModelScope.launch {
            unavailable.observeKeys().collect { keys ->
                goneKeys = keys
                markDownloaded()
            }
        }
    }

    /**
     * Сколько файлов каждого поста уже отмечено скачанными; пересчёт после
     * каждой загрузки. В фоне: постов бывают сотни, а журнал может ждать
     * записи с другого потока. Новый пересчёт отменяет старый, так что
     * остаётся посчитанное по последним постам.
     */
    private fun markDownloaded() {
        markJob?.cancel()
        markJob = viewModelScope.launch {
            val snapshot = _state.value
            val gone = goneKeys
            val marks = withContext(Dispatchers.IO) {
                snapshot.posts.mapNotNull { post ->
                    val drive = if (su.afk.kemonos.pawchive.download.PawFileKind.DRIVE in snapshot.defaultKinds) {
                        driveIndex.keysFor(post.service, post.userId, post.id)
                    } else {
                        emptySet()
                    }
                    val keys = post.fileKeys(snapshot.defaultKinds) + drive
                    PostMark.of(keys, ledger::containsKey, gone)?.let { post.id to it }
                }.toMap()
            }
            _state.update { it.copy(downloaded = marks) }
        }
    }

    fun refresh() {
        repository.invalidate(dest.service, dest.creatorId)
        viewModelScope.launch { fetch(reset = true) }
    }

    fun loadMore() {
        if (_state.value.endReached) return
        viewModelScope.launch { fetch(reset = false) }
    }

    fun back() {
        navigationManager.back()
    }

    fun openPost(post: PostDomain) {
        viewModelScope.launch {
            val destination: NavKey = postNavigator.getCreatorPostDest(
                id = dest.creatorId,
                service = dest.service,
                postId = post.id,
                showBarCreator = false,
            )
            navigationManager.navigate(destination)
        }
    }

    private var forgetKeys: Set<String> = emptySet()
    private var forgetJob: Job? = null

    /**
     * Counts this creator's download records: reads every post (not only the
     * ones on screen) and looks up their files. The dialog then asks.
     */
    fun askForget() {
        forgetJob?.cancel()
        forgetKeys = emptySet()
        _state.update { it.copy(forget = ForgetRecords.Counting, forgotten = null) }
        forgetJob = viewModelScope.launch {
            try {
                val (posts, keys, recorded) = withContext(Dispatchers.IO) {
                    val posts = repository.allPosts(dest.service, dest.creatorId)
                    val keys = creatorFileKeys(posts) { driveIndex.keysFor(it.service, it.userId, it.id) }
                    Triple(posts.size, keys, ledger.countOf(keys))
                }
                forgetKeys = keys
                _state.update { it.copy(forget = ForgetRecords.Ready(recorded, posts)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(forget = ForgetRecords.Failed(error.message ?: error.javaClass.simpleName)) }
            }
        }
    }

    /** Forgets the records counted by [askForget]; the next download of this creator fetches those files again. */
    fun confirmForget() {
        val keys = forgetKeys
        forgetKeys = emptySet()
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) { ledger.forget(keys) }
            _state.update { it.copy(forget = null, forgotten = removed) }
        }
    }

    fun dismissForget() {
        forgetJob?.cancel()
        forgetKeys = emptySet()
        _state.update { it.copy(forget = null) }
    }

    fun downloadPost(post: PostDomain, kinds: Set<PawFileKind>) {
        scheduler.enqueue(
            PawDownloadRequest(
                service = dest.service,
                creatorId = dest.creatorId,
                creatorName = dest.creatorName.ifBlank { dest.creatorId },
                postId = post.id,
                kinds = kinds,
                snapshotPath = runCatching { handoff.save(post) }.getOrNull(),
            )
        )
        _state.update { it.copy(message = "started") }
    }

    fun onLevelPick(key: su.afk.kemonos.pawchive.levels.PawSortKey) =
        levels.update(su.afk.kemonos.pawchive.levels.PawLevel.POST) { it.pick(key) }

    fun onLevelQuery(query: String) =
        levels.update(su.afk.kemonos.pawchive.levels.PawLevel.POST) { it.copy(query = query) }

    fun onLevelReset() = levels.reset(su.afk.kemonos.pawchive.levels.PawLevel.POST)

    fun startSelecting() = _state.update { it.copy(selecting = true) }

    fun stopSelecting() = _state.update { it.copy(selecting = false, selected = emptySet()) }

    fun toggleSelected(post: PostDomain) = _state.update {
        val next = if (post.id in it.selected) it.selected - post.id else it.selected + post.id
        it.copy(selected = next)
    }

    /** Все загруженные на сейчас посты; дальше по ленте листать придётся самому. */
    fun selectAllLoaded() = _state.update { state ->
        /**
         * Скачанные целиком не выбираются: повторно их всё равно не скачать. Как
         * и посты, где остались только файлы, которых у источника нет.
         */
        val notDone = state.shown.filter { post -> state.downloaded[post.id]?.complete != true }
        state.copy(selected = notDone.map { it.id }.toSet())
    }

    /**
     * Выбранные посты одной работой.
     *
     * Список целиком уходит воркеру файлом, как одиночный пост: ленту
     * автора заново листать не нужно.
     */
    fun downloadSelected(kinds: Set<PawFileKind>) {
        val current = _state.value
        val chosen = current.posts.filter { it.id in current.selected }
        if (chosen.isEmpty()) return
        val batch = runCatching { handoff.saveMany(chosen) }.getOrNull() ?: return
        scheduler.enqueue(
            PawDownloadRequest(
                service = dest.service,
                creatorId = dest.creatorId,
                creatorName = dest.creatorName.ifBlank { dest.creatorId },
                postId = null,
                kinds = kinds,
                batchPath = batch,
            )
        )
        _state.update { it.copy(message = "started", selecting = false, selected = emptySet()) }
    }

    private suspend fun fetch(reset: Boolean) {
        if (!gate.tryLock()) return
        try {
            val offset = if (reset) 0 else _state.value.nextOffset
            _state.update {
                if (reset) it.copy(loading = true, error = null, endReached = false)
                else it.copy(loadingMore = true, error = null)
            }

            val chunk = repository.page(dest.service, dest.creatorId, offset)
            _state.update { current ->
                val merged = if (reset) chunk else (current.posts + chunk).distinctBy { it.id }
                current.copy(
                    loading = false,
                    loadingMore = false,
                    posts = merged,
                    nextOffset = offset + chunk.size,
                    endReached = chunk.size < PawPostsRepository.PAGE_SIZE,
                ).arranged()
            }
            markDownloaded()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _state.update { it.copy(loading = false, loadingMore = false, error = error.message ?: "failed") }
        } finally {
            gate.unlock()
        }
    }
}
