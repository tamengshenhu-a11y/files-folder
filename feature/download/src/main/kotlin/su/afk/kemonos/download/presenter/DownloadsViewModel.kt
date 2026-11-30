package su.afk.kemonos.download.presenter

import android.app.DownloadManager
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import su.afk.kemonos.download.api.IArchivePasswordRetry
import su.afk.kemonos.download.api.IBulkDownloadCanceller
import su.afk.kemonos.download.api.IDownloadFolderOpener
import su.afk.kemonos.download.api.IDownloadRelocation
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.download.domain.usecase.DeleteDownloadUseCase
import su.afk.kemonos.download.domain.usecase.DeleteDownloadsUseCase
import su.afk.kemonos.download.domain.usecase.RestartDownloadUseCase
import su.afk.kemonos.download.domain.usecase.DownloadFeeder
import su.afk.kemonos.download.domain.usecase.StopDownloadUseCase
import su.afk.kemonos.download.domain.usecase.StopDownloadsUseCase
import su.afk.kemonos.download.domain.usecase.CancelDownloadsUseCase
import su.afk.kemonos.download.presenter.model.DownloadUiItem
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.error.error.storage.RetryStorage
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.download.domain.usecase.ObserveTrackedDownloadsUseCase
import su.afk.kemonos.download.domain.usecase.UpdateDownloadRuntimeStateUseCase
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import su.afk.kemonos.ui.presenter.baseViewModel.BaseViewModel
import su.afk.kemonos.ui.presenter.baseViewModel.UiEffect
import su.afk.kemonos.ui.presenter.baseViewModel.getSerializableState
import su.afk.kemonos.ui.presenter.baseViewModel.setSerializableState
import javax.inject.Inject

@HiltViewModel
internal class DownloadsViewModel @Inject constructor(
    private val downloadManagerDataSource: DownloadManagerDataSource,
    private val stopDownloadUseCase: StopDownloadUseCase,
    private val restartDownloadUseCase: RestartDownloadUseCase,
    private val feeder: DownloadFeeder,
    private val stopDownloadsUseCase: StopDownloadsUseCase,
    private val cancelDownloadsUseCase: CancelDownloadsUseCase,
    private val deleteDownloadUseCase: DeleteDownloadUseCase,
    private val deleteDownloadsUseCase: DeleteDownloadsUseCase,
    private val observeTrackedDownloads: ObserveTrackedDownloadsUseCase,
    private val updateDownloadRuntimeState: UpdateDownloadRuntimeStateUseCase,
    private val uiSetting: IUiSettingsReader,
    private val navigationManager: NavigationManager,
    savedStateHandle: SavedStateHandle,
    override val errorHandler: IErrorHandlerUseCase,
    override val retryStorage: RetryStorage,
    private val archiveRetries: Set<@JvmSuppressWildcards IArchivePasswordRetry>,
    private val bulkCancellers: Set<@JvmSuppressWildcards IBulkDownloadCanceller>,
    private val relocation: java.util.Optional<IDownloadRelocation>,
    private val folderOpener: java.util.Optional<IDownloadFolderOpener>,
    private val sources: java.util.Optional<su.afk.kemonos.download.api.IDownloadSourceResolver>,
) : BaseViewModel<DownloadsState.State, DownloadsState.Event, UiEffect>(savedStateHandle) {
    private val refreshMutex = Mutex()
    private val speedMap = mutableMapOf<Long, SpeedPoint>()
    private val lastSnapshots = mutableMapOf<Long, DownloadSnapshot>()
    private var tracked: List<TrackedDownload> = emptyList()
    private val trackedById = mutableMapOf<Long, TrackedDownload>()

    override fun createInitialState(): DownloadsState.State =
        savedStateHandle.getSerializableState<DownloadsPersistedState>(KEY_STATE)?.toState()
            ?: DownloadsState.State()

    override fun saveToSavedState(state: DownloadsState.State) {
        savedStateHandle.setSerializableState(KEY_STATE, state.toPersistedState())
    }

    override fun onEvent(event: DownloadsState.Event) {
        when (event) {
            DownloadsState.Event.BackClick -> navigationManager.back()
            is DownloadsState.Event.SelectFilter -> setState { copy(selectedFilter = event.filter) }
            is DownloadsState.Event.StopDownload -> stopDownload(event.downloadId)
            is DownloadsState.Event.RestartDownload -> restartDownload(event.downloadId)
            DownloadsState.Event.RestartAllDownloads -> restartAllDownloads()
            DownloadsState.Event.StopAllDownloads -> stopAllDownloads()
            DownloadsState.Event.CancelAllDownloads -> cancelAllDownloads()
            DownloadsState.Event.ClearFailedDownloads -> clearFailedDownloads()
            is DownloadsState.Event.DeleteDownload -> deleteDownload(event.downloadId)
            DownloadsState.Event.DeleteCompletedDownloads -> deleteCompletedDownloads()
            is DownloadsState.Event.SubmitArchivePassword -> submitArchivePassword(event.downloadId, event.password)
        }
    }

    override fun onRetry() {
        viewModelScope.launch {
            refreshAllNow()
        }
    }

    init {
        observeUiSetting()

        /** Ждущие места могли остаться с прошлого раза, когда ничего не качалось и раздавать было некому. */
        feeder.kick()

        viewModelScope.launch {
            observeTrackedDownloads().collect { items ->
                refreshMutex.withLock {
                    tracked = items
                    trackedById.clear()
                    items.forEach { trackedById[it.downloadId] = it }
                    refreshInternal(onlyActive = false)
                }
            }
        }

        viewModelScope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                refreshActiveNow()
            }
        }
    }

    private fun observeUiSetting() {
        uiSetting.prefs
            .distinctUntilChanged()
            .onEach { model ->
                setState { copy(uiSettingModel = model) }
            }
            .launchIn(viewModelScope)
    }

    private suspend fun refreshAllNow() {
        refreshMutex.withLock {
            refreshInternal(onlyActive = false)
        }
    }

    private fun restartDownload(downloadId: Long) {
        reEnqueueDownload(downloadId)
    }

    private fun stopDownload(downloadId: Long) {
        viewModelScope.launch {
            stopDownloadUseCase(downloadId)
            refreshMutex.withLock {
                speedMap.remove(downloadId)
                lastSnapshots.remove(downloadId)
                refreshInternal(onlyActive = false)
            }
        }
    }

    private fun reEnqueueDownload(downloadId: Long) {
        viewModelScope.launch {
            val trackedItem = refreshMutex.withLock {
                trackedById[downloadId]
            } ?: return@launch

            restartDownloadUseCase(trackedItem)
            refreshMutex.withLock {
                speedMap.remove(downloadId)
                lastSnapshots.remove(downloadId)
                refreshInternal(onlyActive = false)
            }
        }
    }

    private fun restartAllDownloads() {
        viewModelScope.launch {
            val trackedItems = refreshMutex.withLock {
                currentState.items
                    .filter { it.isRestartable }
                    .mapNotNull { trackedById[it.downloadId] }
            }
            if (trackedItems.isEmpty()) return@launch

            /**
             * Не разом, а по мере мест у загрузчика: десять перезапусков разом
             * давали одиннадцать одновременных загрузок при просьбе о пяти.
             */
            feeder.restartLater(trackedItems)
            val restartedIds = trackedItems.map { it.downloadId }
            refreshMutex.withLock {
                restartedIds.forEach { downloadId ->
                    speedMap.remove(downloadId)
                    lastSnapshots.remove(downloadId)
                }
                refreshInternal(onlyActive = false)
            }
        }
    }

    /**
     * Останавливает всю активную очередь.
     *
     * Массовая загрузка автора ставит сотни файлов, и снимать их по одному
     * бессмысленно: список к этому моменту уже длиннее экрана.
     */
    private fun stopAllDownloads() {
        viewModelScope.launch {
            val activeDownloads = activeTrackedDownloads()
            if (activeDownloads.isEmpty()) return@launch

            stopDownloadsUseCase(activeDownloads)
            refreshMutex.withLock {
                activeDownloads.forEach { downloadId ->
                    speedMap.remove(downloadId.downloadId)
                    lastSnapshots.remove(downloadId.downloadId)
                }
                refreshInternal(onlyActive = false)
            }
        }
    }

    private fun cancelAllDownloads() {
        viewModelScope.launch {
            bulkCancellers.forEach { runCatching { it.cancelQueuedWork() } }
            val targets = refreshMutex.withLock { cancellableDownloads() }
            if (targets.isNotEmpty()) {
                bulkCancellers.forEach { runCatching { it.forgetUrls(targets.map { item -> item.url }) } }
                cancelDownloadsUseCase(targets)
            }
            refreshMutex.withLock {
                targets.forEach { download ->
                    speedMap.remove(download.downloadId)
                    lastSnapshots.remove(download.downloadId)
                }
                refreshInternal(onlyActive = false)
            }
        }
    }

    private fun clearFailedDownloads() {
        viewModelScope.launch {
            val failed = refreshMutex.withLock {
                currentState.items
                    .filter { it.status == DownloadManager.STATUS_FAILED }
                    .mapNotNull { trackedById[it.downloadId] }
            }
            if (failed.isEmpty()) return@launch
            bulkCancellers.forEach { runCatching { it.forgetUrls(failed.map { it.url }) } }
            cancelDownloadsUseCase(failed)
            refreshMutex.withLock {
                failed.forEach { download ->
                    speedMap.remove(download.downloadId)
                    lastSnapshots.remove(download.downloadId)
                }
                refreshInternal(onlyActive = false)
            }
        }
    }

    private fun cancellableDownloads(): List<TrackedDownload> =
        currentState.items
            .filter { it.status != DownloadManager.STATUS_SUCCESSFUL }
            .mapNotNull { trackedById[it.downloadId] }

    private suspend fun activeTrackedDownloads(): List<TrackedDownload> = refreshMutex.withLock {
        currentState.items
            .filter { it.status.isActiveDownloadStatus() }
            .mapNotNull { trackedById[it.downloadId] }
    }

    private fun deleteDownload(downloadId: Long) {
        viewModelScope.launch {
            deleteDownloadUseCase(downloadId)
            refreshMutex.withLock {
                speedMap.remove(downloadId)
                lastSnapshots.remove(downloadId)
                refreshInternal(onlyActive = false)
            }
        }
    }

    private fun deleteCompletedDownloads() {
        viewModelScope.launch {
            val completedIds = refreshMutex.withLock {
                currentState.items
                    .filter { it.status == DownloadManager.STATUS_SUCCESSFUL }
                    .map { it.downloadId }
            }
            if (completedIds.isEmpty()) return@launch

            deleteDownloadsUseCase(completedIds)
            refreshMutex.withLock {
                completedIds.forEach { downloadId ->
                    speedMap.remove(downloadId)
                    lastSnapshots.remove(downloadId)
                }
                refreshInternal(onlyActive = false)
            }
        }
    }

    private suspend fun refreshActiveNow() {
        refreshMutex.withLock {
            refreshInternal(onlyActive = true)
        }
    }

    private suspend fun refreshInternal(onlyActive: Boolean) {
        if (tracked.isEmpty()) {
            speedMap.clear()
            lastSnapshots.clear()
            setState {
                copy(
                    isLoading = false,
                    items = emptyList(),
                    lastUpdatedMs = System.currentTimeMillis(),
                )
            }
            return
        }

        speedMap.keys.retainAll(trackedById.keys)
        lastSnapshots.keys.retainAll(trackedById.keys)

        val idsForQuery = ArrayList<Long>(tracked.size)
        tracked.forEach { item ->
            if (!onlyActive || lastSnapshots[item.downloadId]?.status.isActiveStatus()) {
                idsForQuery += item.downloadId
            }
        }

        val snapshots = if (idsForQuery.isNotEmpty()) {
            downloadManagerDataSource.querySnapshots(idsForQuery)
        } else {
            emptyMap()
        }
        if (snapshots.isNotEmpty()) {
            lastSnapshots.putAll(snapshots)
        }
        /**
         * Строки, которых у загрузчика больше нет, — снятые: «Остановить всё»
         * над списком, отмена очереди. Без этого список держал их последний
         * снимок и показывал «Загружается, 0 B/s», пока экран не пересоздадут.
         */
        idsForQuery.forEach { id -> if (id >= 0 && id !in snapshots) lastSnapshots.remove(id) }

        val nowMs = System.currentTimeMillis()

        val moves = relocation.orElse(null)
        val resolver = sources.orElse(null)
        val uiItems = tracked.map { item ->
            val snapshot = lastSnapshots[item.downloadId]
            val speed = calcSpeed(item.downloadId, snapshot, nowMs)
            DownloadUiItem.from(
                tracked = item,
                snapshot = snapshot,
                speedBytesPerSec = speed,
            ).let { ui -> if (moves == null) ui else relocate(ui, moves) }
                .let { ui ->
                    /** `gdrive://…` человеку ничего не скажет: показываем и копируем адрес страницы файла. */
                    val web = ui.remoteUri?.takeIf { resolver?.handles(it) == true }?.let { resolver?.webUrl(it) }
                    if (web == null) ui else ui.copy(remoteUri = web)
                }
        }

        persistFailedItems(uiItems = uiItems, seenAtMs = nowMs)

        setState {
            copy(
                isLoading = false,
                items = uiItems,
                lastUpdatedMs = nowMs,
            )
        }
    }

    /** Путь загрузчика → где файл теперь. Перенесённый файл больше не переезжает: считается один раз. */
    private val relocatedUris = HashMap<String, String>()

    private fun relocate(ui: DownloadUiItem, moves: IDownloadRelocation): DownloadUiItem {
        val uri = ui.localUri ?: return ui
        if (ui.status != DownloadManager.STATUS_SUCCESSFUL) return ui
        relocatedUris[uri]?.let { return ui.copy(localUri = it) }
        val moved = ui.relocated(moves)
        moved.localUri?.takeIf { it != uri }?.let { relocatedUris[uri] = it }
        return moved
    }

    /**
     * Папка готового файла внутри приложения, если оно умеет её показать.
     * @return false — пусть откроет система.
     */
    fun openFolderInApp(localUri: String): Boolean {
        val opener = folderOpener.orElse(null) ?: return false
        val path = runCatching { android.net.Uri.parse(localUri) }.getOrNull()
            ?.takeIf { it.scheme.equals("file", ignoreCase = true) }
            ?.path ?: return false
        return runCatching { opener.openFolderOf(java.io.File(path)) }.getOrDefault(false)
    }

    private fun submitArchivePassword(downloadId: Long, password: String) {
        viewModelScope.launch {
            archiveRetries.forEach { runCatching { it.retry(downloadId, password) } }
            refreshAllNow()
        }
    }

    private suspend fun persistFailedItems(
        uiItems: List<DownloadUiItem>,
        seenAtMs: Long,
    ) {
        uiItems.asSequence()
            .filter { it.status == DownloadManager.STATUS_FAILED }
            .forEach { item ->
                val current = trackedById[item.downloadId]
                val statusChanged = current?.lastStatus != item.status
                val reasonChanged = current?.lastReason != item.reasonCode

                if (statusChanged || reasonChanged) {
                    updateDownloadRuntimeState(
                        downloadId = item.downloadId,
                        lastStatus = item.status,
                        lastReason = item.reasonCode,
                        lastErrorLabel = item.reasonCode?.toString(),
                        lastSeenAtMs = seenAtMs,
                    )
                }
            }
    }

    private fun calcSpeed(id: Long, snapshot: DownloadSnapshot?, nowMs: Long): Long {
        if (snapshot == null) return 0L
        val prev = speedMap[id]
        val currentBytes = snapshot.bytesDownloaded.coerceAtLeast(0L)
        speedMap[id] = SpeedPoint(bytes = currentBytes, timestampMs = nowMs)

        if (snapshot.status != DownloadManager.STATUS_RUNNING || prev == null) return 0L
        val dt = nowMs - prev.timestampMs
        if (dt <= 0L) return 0L
        val db = (currentBytes - prev.bytes).coerceAtLeast(0L)
        return (db * 1000L) / dt
    }
}

private typealias DownloadSnapshot = su.afk.kemonos.download.domain.model.DownloadManagerSnapshot

private data class SpeedPoint(
    val bytes: Long,
    val timestampMs: Long,
)

private const val POLL_INTERVAL_MS = 1000L
private const val KEY_STATE = "downloads_state"

private fun Int?.isActiveStatus(): Boolean =
    this == DownloadManager.STATUS_PENDING ||
            this == DownloadManager.STATUS_RUNNING ||
            this == DownloadManager.STATUS_PAUSED

private fun Int.isActiveDownloadStatus(): Boolean =
    this == DownloadManager.STATUS_PENDING ||
            this == DownloadManager.STATUS_RUNNING ||
            this == DownloadManager.STATUS_PAUSED
