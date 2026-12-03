package su.afk.kemonos.vault.extract

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

sealed interface UnpackPhase {
    data object Ready : UnpackPhase
    data class Running(val done: Int, val total: Int) : UnpackPhase
    data class Finished(val result: UnpackResult) : UnpackPhase
}

data class UnpackDialogState(
    val archive: File,
    val creator: String?,
    /** null while checking, or when the archive could not be read. */
    val encrypted: Boolean?,
    val saved: List<String>,
    val password: String = "",
    val layout: Layout,
    val flatten: Boolean,
    val deleteArchive: Boolean,
    val renameLikeDownloads: Boolean,
    val phase: UnpackPhase = UnpackPhase.Ready,
) {
    val target: File get() = Unpacker.targetFolder(archive, layout)
}

/**
 * The unpack dialog, shared by Browse and Unpack.
 *
 * The choices made here become the defaults for the next archive and for
 * archives unpacked right after a download.
 */
@HiltViewModel
class UnpackViewModel @Inject constructor(
    private val service: ExtractService,
) : ViewModel() {

    private val _dialog = MutableStateFlow<UnpackDialogState?>(null)
    val dialog: StateFlow<UnpackDialogState?> = _dialog.asStateFlow()

    private var job: Job? = null
    @Volatile private var cancelRequested = false

    fun open(archive: File) {
        if (_dialog.value?.phase is UnpackPhase.Running) return
        val settings = service.settings.value
        viewModelScope.launch {
            val creator = service.creatorOf(archive)
            _dialog.value = UnpackDialogState(
                archive = archive,
                creator = creator,
                encrypted = null,
                saved = service.passwords.passwordsFor(creator),
                layout = settings.layout,
                flatten = settings.flatten,
                deleteArchive = settings.deleteArchive,
                renameLikeDownloads = settings.renameLikeDownloads,
            )
            /** The same remembered header check as the lists, so the dialog agrees with their lock marks. */
            val encrypted = withContext(Dispatchers.IO) {
                if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(archive)) {
                    /** What the archive said when it was uploaded, kept in its encrypted head. */
                    service.lockedInVault(archive)
                } else when (service.checks.statusOf(archive)) {
                    ArchiveStatus.LOCKED -> true
                    ArchiveStatus.OPEN -> false
                    else -> null
                }
            }
            _dialog.update { it?.copy(encrypted = encrypted) }
        }
    }

    fun dismiss() {
        if (_dialog.value?.phase is UnpackPhase.Running) return
        _dialog.value = null
    }

    fun setPassword(value: String) = _dialog.update { it?.copy(password = value, phase = UnpackPhase.Ready) }
    fun setLayout(value: Layout) = _dialog.update { it?.copy(layout = value) }
    fun setFlatten(value: Boolean) = _dialog.update { it?.copy(flatten = value) }
    fun setDelete(value: Boolean) = _dialog.update { it?.copy(deleteArchive = value) }
    fun setRename(value: Boolean) = _dialog.update { it?.copy(renameLikeDownloads = value) }

    /** Back to the form after a wrong password, keeping what was typed. */
    fun retry() = _dialog.update { it?.copy(phase = UnpackPhase.Ready) }

    fun start() {
        val current = _dialog.value ?: return
        if (current.phase is UnpackPhase.Running) return
        cancelRequested = false
        _dialog.update { it?.copy(phase = UnpackPhase.Running(0, 0)) }
        job = viewModelScope.launch {
            /** Saving the choices commits SharedPreferences: disk work, kept off the main thread. */
            withContext(Dispatchers.IO) {
                service.updateSettings { ExtractSettings(current.layout, current.flatten, current.deleteArchive, current.renameLikeDownloads) }
            }
            val watch = launch {
                service.running.collect { running ->
                    /** One unpack at a time: while this one runs, the running one is this one. */
                    if (running != null) {
                        _dialog.update { it?.copy(phase = UnpackPhase.Running(running.done, running.total)) }
                    }
                }
            }
            val options = UnpackOptions(current.layout, current.flatten, current.deleteArchive, current.renameLikeDownloads)
            val typed = listOfNotNull(current.password.trim().takeIf { it.isNotEmpty() })
            val result = if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(current.archive)) {
                service.unpackVault(current.archive, options, typed, cancelled = { cancelRequested })
            } else {
                service.unpack(current.archive, options, typed, cancelled = { cancelRequested })
            }
            watch.cancel()
            _dialog.update {
                it?.copy(
                    phase = UnpackPhase.Finished(result),
                    saved = service.passwords.passwordsFor(current.creator),
                )
            }
        }
    }

    fun cancel() {
        cancelRequested = true
    }
}
