package su.afk.kemonos.pawchive.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.posts.PawPostsRepository
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.preferences.ui.IUiSettingsWriter
import javax.inject.Inject

data class PawSettingsState(
    val concurrency: Int = 5,
    val wifiOnly: Boolean = false,
    val folderMode: DownloadFolderMode = DownloadFolderMode.CREATOR_POST_ID,
    val rootFolder: String = PawSite.DOWNLOAD_ROOT,
    val addServiceName: Boolean = false,
    val kinds: Set<PawFileKind> = PawFileKind.ALL,
    /** Типы в настройке «по умолчанию»: Drive — только в сборке, которая его качает. */
    val kindChoices: List<PawFileKind> = PawFileKind.choices(driveSupported = false),
    /** У сборки есть свой экран учётных записей Google для ссылок Drive. */
    val driveAccounts: Boolean = false,
    val thumb: ThumbSize = ThumbSize.SMALL,
    val cacheMb: Int = 300,
    val message: String? = null,
    val deleteArchive: Boolean = true,
    val canWriteShared: Boolean = false,
    val placeAtStorageRoot: Boolean = false,
    /** Загрузки уходят в собственное место сборки ([su.afk.kemonos.pawchive.storage.PawSaveTarget]): его описание. */
    val ownPlace: String? = null,
    /** Файлов в PawFileLedger. */
    val remembered: Int = 0,
    /** Файлов и ссылок, которых у источника нет ([su.afk.kemonos.pawchive.download.PawUnavailableFiles]). */
    val unavailable: Int = 0,
)

@HiltViewModel
class PawSettingsViewModel @Inject constructor(
    private val reader: IUiSettingsReader,
    private val writer: IUiSettingsWriter,
    private val store: PawSettingsStore,
    private val imageLoader: ImageLoader,
    private val posts: PawPostsRepository,
    private val navigationManager: NavigationManager,
    private val ledger: su.afk.kemonos.pawchive.download.PawFileLedger,
    private val unavailable: su.afk.kemonos.pawchive.download.PawUnavailableFiles,
    drive: su.afk.kemonos.pawchive.drive.PawDriveDownloads,
    private val driveScreen: java.util.Optional<su.afk.kemonos.pawchive.drive.PawDriveAccountsScreen>,
    saveTarget: java.util.Optional<su.afk.kemonos.pawchive.storage.PawSaveTarget>,
) : ViewModel() {

    private val _state = MutableStateFlow(
        PawSettingsState(
            kindChoices = PawFileKind.choices(drive.supported),
            driveAccounts = drive.supported && driveScreen.isPresent,
            ownPlace = saveTarget.orElse(null)?.settingsDescription(),
        ),
    )

    /** Экран учётных записей Google; null — в сборке его нет. */
    fun driveAccountsIntent(context: android.content.Context): android.content.Intent? =
        driveScreen.orElse(null)?.intent(context, prompt = false)
    val state: StateFlow<PawSettingsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            reader.prefs.collect { prefs ->
                _state.update {
                    it.copy(
                        concurrency = prefs.downloadConcurrency.coerceIn(1, 5),
                        wifiOnly = prefs.downloadWifiOnly,
                        folderMode = prefs.downloadFolderMode,
                        rootFolder = prefs.downloadRootFolder.ifBlank { PawSite.DOWNLOAD_ROOT },
                        addServiceName = prefs.addServiceName,
                        cacheMb = prefs.coilCacheSizeMb.coerceIn(100, 500),
                    )
                }
            }
        }
        viewModelScope.launch {
            store.local.collect { local ->
                _state.update {
                    it.copy(
                        kinds = local.defaultKinds,
                        thumb = local.thumb,
                        deleteArchive = local.deleteArchiveAfterExtract,
                        placeAtStorageRoot = local.placeAtStorageRoot,
                    )
                }
            }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ledger.size() }
            ledger.count.collect { count -> _state.update { it.copy(remembered = count.coerceAtLeast(0)) } }
        }
        viewModelScope.launch {
            unavailable.observeCount().collect { count -> _state.update { it.copy(unavailable = count) } }
        }
        refreshStorage()
    }

    fun back() = navigationManager.back()

    fun setConcurrency(value: Int) {
        viewModelScope.launch { writer.setDownloadConcurrency(value) }
    }

    fun setWifiOnly(value: Boolean) {
        viewModelScope.launch { writer.setDownloadWifiOnly(value) }
    }

    fun setFolderMode(mode: DownloadFolderMode) {
        viewModelScope.launch { writer.setDownloadFolderMode(mode) }
    }

    fun setRootFolder(value: String) {
        _state.update { it.copy(rootFolder = value) }
    }

    fun saveRootFolder() {
        viewModelScope.launch {
            writer.setDownloadRootFolder(_state.value.rootFolder.trim().ifBlank { PawSite.DOWNLOAD_ROOT })
            _state.update { it.copy(message = "saved") }
        }
    }

    fun setAddServiceName(value: Boolean) {
        viewModelScope.launch { writer.setAddServiceName(value) }
    }

    fun toggleKind(kind: PawFileKind) {
        val current = _state.value.kinds
        val next = if (kind in current) current - kind else current + kind
        store.setDefaultKinds(next)
    }

    fun setThumb(size: ThumbSize) = store.setThumb(size)

    fun refreshStorage() {
        _state.update { it.copy(canWriteShared = PawStorage.canWriteSharedRoot()) }
    }

    fun setDeleteArchive(value: Boolean) = store.setDeleteArchiveAfterExtract(value)

    fun setPlaceAtStorageRoot(value: Boolean) = store.setPlaceAtStorageRoot(value)

    fun clearUnavailable() {
        viewModelScope.launch {
            unavailable.clear()
            _state.update { it.copy(message = "unavailable-cleared") }
        }
    }

    fun clearLedger() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ledger.clear() }
            _state.update { it.copy(message = "ledger-cleared") }
        }
    }

    fun moveExisting() {
        viewModelScope.launch {
            val name = _state.value.rootFolder.ifBlank { PawSite.DOWNLOAD_ROOT }
            val count = withContext(Dispatchers.IO) {
                val names = listOf(name, PawSite.DOWNLOAD_ROOT).distinct()
                names.sumOf { PawStorage.moveExistingFromDownloads(it, store.read().placeAtStorageRoot) }
            }
            _state.update { it.copy(message = "moved:$count") }
        }
    }

    fun setCacheMb(mb: Int) {
        viewModelScope.launch { writer.setCoilCacheSizeMb(mb) }
    }

    @OptIn(ExperimentalCoilApi::class)
    fun clearCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                imageLoader.memoryCache?.clear()
                imageLoader.diskCache?.clear()
            }
            posts.clearPages()
            _state.update { it.copy(message = "cleared") }
        }
    }
}
