package su.afk.kemonos.pawchive.posts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import su.afk.kemonos.creatorPost.api.ICreatorPostNavigator
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pawchive.PawDestination
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawDownloadScheduler
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.PawPostHandoff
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
)

@HiltViewModel(assistedFactory = PostsViewModel.Factory::class)
class PostsViewModel @AssistedInject constructor(
    @Assisted private val dest: PawDestination.Posts,
    private val repository: PawPostsRepository,
    private val scheduler: PawDownloadScheduler,
    private val postNavigator: ICreatorPostNavigator,
    private val navigationManager: NavigationManager,
    private val handoff: PawPostHandoff,
    private val settings: PawSettingsStore,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(dest: PawDestination.Posts): PostsViewModel
    }

    private val _state = MutableStateFlow(PostsState(creatorName = dest.creatorName))
    val state: StateFlow<PostsState> = _state.asStateFlow()

    private val gate = Mutex()

    init {
        viewModelScope.launch {
            settings.local.collect { prefs ->
                _state.update { it.copy(thumb = prefs.thumb, defaultKinds = prefs.defaultKinds) }
            }
        }
        viewModelScope.launch { fetch(reset = true) }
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
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _state.update { it.copy(loading = false, loadingMore = false, error = error.message ?: "failed") }
        } finally {
            gate.unlock()
        }
    }
}
