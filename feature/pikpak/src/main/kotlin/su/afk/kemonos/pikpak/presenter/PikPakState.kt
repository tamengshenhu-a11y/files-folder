package su.afk.kemonos.pikpak.presenter

import su.afk.kemonos.storage.api.repository.pikpak.BulkFailure
import su.afk.kemonos.storage.api.repository.pikpak.PostArchive
import kotlinx.serialization.Serializable
import su.afk.kemonos.pikpak.domain.model.PikPakAccount
import su.afk.kemonos.pikpak.domain.model.PikPakSettings
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.ui.presenter.baseViewModel.UiEvent
import su.afk.kemonos.ui.presenter.baseViewModel.UiState

internal class PikPakState {

    data class State(
        /** Сколько задач в каждом состоянии: считает база, а не экран. */
        val statusCounts: Map<PikPakTransferStatus, Int> = emptyMap(),

        /** Посты, из которых не удалось забрать ни одного файла. */
        val failures: List<BulkFailure> = emptyList(),
        val packedArchives: List<PostArchive> = emptyList(),

        val isLoading: Boolean = true,
        val account: PikPakAccount? = null,
        val settings: PikPakSettings = PikPakSettings(),
        val transfers: List<PikPakTransfer> = emptyList(),
        val selectedFilter: PikPakTransferFilter = PikPakTransferFilter.ALL,

        /** Занято/всего, байты. null — сервер не сообщил или нет аккаунта. */
        val quota: Pair<Long, Long>? = null,

        val signInMode: PikPakSignInMode = PikPakSignInMode.REFRESH_TOKEN,
        val inputToken: String = "",
        val inputLogin: String = "",
        val inputPassword: String = "",
        val inputRemoteRoot: String = "",
        val isSigningIn: Boolean = false,
        val signInError: PikPakSignInError? = null,
    ) : UiState {

        val visibleTransfers: List<PikPakTransfer>
            get() = transfers.filter { selectedFilter.matches(it.status) }

        val canSignIn: Boolean
            get() = !isSigningIn && when (signInMode) {
                PikPakSignInMode.REFRESH_TOKEN -> inputToken.isNotBlank()
                PikPakSignInMode.PASSWORD -> inputLogin.isNotBlank() && inputPassword.isNotBlank()
            }
    }

    sealed interface Event : UiEvent {
        data object BackClick : Event

        data class SelectFilter(val filter: PikPakTransferFilter) : Event
        data class SelectSignInMode(val mode: PikPakSignInMode) : Event

        data class InputTokenChanged(val value: String) : Event
        data class InputLoginChanged(val value: String) : Event
        data class InputPasswordChanged(val value: String) : Event
        data class InputRemoteRootChanged(val value: String) : Event

        data object SignIn : Event
        data object SignOut : Event
        data object SaveRemoteRoot : Event

        data class ToggleEnabled(val value: Boolean) : Event
        data class ToggleKeepLocalCopy(val value: Boolean) : Event
        data class ToggleWifiOnly(val value: Boolean) : Event
        data class ToggleGroupByCreator(val value: Boolean) : Event
        data class ToggleLocalOnly(val value: Boolean) : Event

        data class RetryTransfer(val id: String) : Event
        data class CancelTransfer(val id: String) : Event
        data class DeleteTransfer(val id: String) : Event
        data object ClearFinished : Event

        /** Снять всю очередь переносов, а не по одному файлу. */
        data object CancelAllTransfers : Event
        data object RetryAllFailed : Event
        data object RepairUnfinished : Event
        data object ClearFailures : Event

        /** Взять посты с запакованными архивами заново. */
        data object RetryPackedArchives : Event

        data object ClearPackedArchives : Event
    }
}

/** Почему вход не удался: текст подбирает экран, чтобы не тащить строки в VM. */
internal enum class PikPakSignInError {
    INVALID_CREDENTIALS,
    CAPTCHA_REQUIRED,
    UNKNOWN,
}

internal enum class PikPakSignInMode {
    REFRESH_TOKEN,
    PASSWORD,
}

@Serializable
internal enum class PikPakTransferFilter {
    ALL,
    ACTIVE,
    QUEUED,
    DONE,
    FAILED;

    fun matches(status: PikPakTransferStatus): Boolean = when (this) {
        ALL -> true
        ACTIVE -> status.isRunning
        QUEUED -> status == PikPakTransferStatus.QUEUED ||
                status == PikPakTransferStatus.DOWNLOADED

        DONE -> status == PikPakTransferStatus.DONE
        FAILED -> status == PikPakTransferStatus.FAILED ||
                status == PikPakTransferStatus.CANCELED
    }
}

@Serializable
internal data class PikPakPersistedState(
    val selectedFilter: PikPakTransferFilter = PikPakTransferFilter.ALL,
)
