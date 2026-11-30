package su.afk.kemonos.lite.candidates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import su.afk.kemonos.creatorPost.api.ICreatorPostNavigator
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.lite.LiteDestination
import su.afk.kemonos.lite.download.LiteDownloadGate
import su.afk.kemonos.navigation.NavigationManager

data class CandidatesState(
    val creatorName: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val all: List<DownloadCandidate> = emptyList(),

    /** Какие виды показывать. Пусто — показываем всё. */
    val kinds: Set<CandidateKind> = emptySet(),

    /** Отмеченные к загрузке, по ссылке: имя файла может повториться. */
    val selected: Set<String> = emptySet(),

    val queued: Int = 0,

    /** Загрузки заперты: пока засов не снят, ни одно задание не уйдёт. */
    val stopped: Boolean = false,

    /** Идёт раздача заданий: по ней показывается кнопка остановки. */
    val sending: Boolean = false,
) {
    val visible: List<DownloadCandidate>
        get() = if (kinds.isEmpty()) all else all.filter { it.kind in kinds }

    val counts: Map<CandidateKind, Int>
        get() = all.groupingBy { it.kind }.eachCount()

    val selectedVisible: List<DownloadCandidate>
        get() = visible.filter { it.url in selected }

    /** Видимые файлы, разложенные по постам, в порядке ленты. */
    val visibleByPost: List<PostGroup>
        get() = visible
            .groupBy { it.postId }
            .map { (postId, files) ->
                val first = files.first()

                PostGroup(
                    postId = postId,
                    title = first.postTitle?.takeIf { it.isNotBlank() } ?: "untitled",
                    subtitle = (first.postPublished?.take(10) ?: "") + " · " + files.size + " files",
                    files = files,
                )
            }
}

/** Пост и его файлы: заголовок открывает сам пост. */
data class PostGroup(
    val postId: String,
    val title: String,
    val subtitle: String,
    val files: List<DownloadCandidate>,
)

@HiltViewModel(assistedFactory = CandidatesViewModel.Factory::class)
class CandidatesViewModel @AssistedInject constructor(
    @Assisted private val dest: LiteDestination.Candidates,
    private val repository: LiteCandidatesRepository,
    private val downloadUtil: IDownloadUtil,
    private val gate: LiteDownloadGate,
    private val postNavigator: ICreatorPostNavigator,
    private val navigationManager: NavigationManager,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(dest: LiteDestination.Candidates): CandidatesViewModel
    }

    private val _state = MutableStateFlow(CandidatesState(creatorName = dest.creatorName))
    val state: StateFlow<CandidatesState> = _state.asStateFlow()

    init {
        load()

        viewModelScope.launch {
            gate.stopped.collect { stopped -> _state.update { it.copy(stopped = stopped) } }
        }
    }

    /** Открыть сам пост: посмотреть, что именно забираешь. */
    fun openPost(candidate: DownloadCandidate) {
        viewModelScope.launch {
            val destination: NavKey = postNavigator.getCreatorPostDest(
                id = dest.creatorId,
                service = dest.service,
                postId = candidate.postId,
                showBarCreator = false,
            )

            navigationManager.navigate(destination)
        }
    }

    /** Запереть загрузки. Снимется только следующим запуском. */
    fun stopDownloads() {
        viewModelScope.launch { gate.stop() }
    }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }

        viewModelScope.launch {
            runCatching { repository.candidatesOf(dest.service, dest.creatorId) }
                .onSuccess { items -> _state.update { it.copy(loading = false, all = items) } }
                .onFailure { error ->
                    _state.update { it.copy(loading = false, error = error.message ?: "failed") }
                }
        }
    }

    fun toggleKind(kind: CandidateKind) {
        _state.update { current ->
            val kinds = if (kind in current.kinds) current.kinds - kind else current.kinds + kind
            current.copy(kinds = kinds)
        }
    }

    fun toggle(candidate: DownloadCandidate) {
        _state.update { current ->
            val selected = if (candidate.url in current.selected) {
                current.selected - candidate.url
            } else {
                current.selected + candidate.url
            }
            current.copy(selected = selected)
        }
    }

    /** Отметить всё, что сейчас видно: это и есть «выбрать весь вид». */
    fun selectAllVisible() {
        _state.update { current ->
            current.copy(selected = current.selected + current.visible.map { it.url })
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selected = emptySet()) }
    }

    /**
     * Ставит отмеченное в очередь системного загрузчика.
     *
     * По одному, с паузой: держатель файловых серверов просил не чаще запроса
     * в секунду и не больше пяти одновременно. Очередь поэтому наполняется
     * постепенно, а не залпом.
     */
    fun downloadSelected() {
        val chosen = _state.value.all.filter { it.url in _state.value.selected }
        if (chosen.isEmpty()) return

        /** Запуск — это и есть явное согласие: засов снимается здесь и только здесь. */
        gate.allowStart()

        _state.update { it.copy(queued = 0, sending = true) }

        viewModelScope.launch {
            chosen.forEach { candidate ->
                /**
                 * Спрашиваем перед каждым заданием.
                 *
                 * Между двумя файлами проходит не меньше секунды, и остановка
                 * почти всегда приходится на этот промежуток. Проверка один раз
                 * на запуск означала бы, что после «стоп» уедет ещё весь
                 * оставшийся список.
                 */
                if (gate.isStopped()) return@forEach

                downloadUtil.awaitDownloadSlot()

                if (gate.isStopped()) return@forEach

                downloadUtil.enqueueSystemDownload(
                    url = candidate.url,
                    fileName = candidate.sourceName,
                    service = dest.service,
                    creatorName = _state.value.creatorName.ifBlank { dest.creatorId },
                    postId = candidate.postId,
                    postTitle = candidate.postTitle,
                    postIndex = candidate.postIndex,
                    postPublished = candidate.postPublished,
                    fileIndex = candidate.fileIndex,
                )

                _state.update { it.copy(queued = it.queued + 1) }
            }

            _state.update { it.copy(sending = false, selected = if (gate.isStopped()) it.selected else emptySet()) }
        }
    }
}
