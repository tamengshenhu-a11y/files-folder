package su.afk.kemonos.pikpak.presenter

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import su.afk.kemonos.error.error.IErrorHandlerUseCase
import su.afk.kemonos.error.error.storage.RetryStorage
import su.afk.kemonos.navigation.NavigationManager
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.pikpak.data.settings.PikPakSettingsStore
import su.afk.kemonos.pikpak.domain.repository.IPikPakAccountRepository
import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.pikpak.domain.repository.PikPakSignInResult
import su.afk.kemonos.pikpak.domain.useCase.PikPakTransferEnqueuer
import su.afk.kemonos.pikpak.domain.useCase.RepairUnfinishedUploads
import su.afk.kemonos.pikpak.work.PikPakTransferScheduler
import su.afk.kemonos.storage.api.repository.pikpak.IBulkFailureRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPostArchiveRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPostUploadRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.ui.presenter.baseViewModel.BaseViewModel
import su.afk.kemonos.ui.presenter.baseViewModel.UiEffect
import su.afk.kemonos.ui.presenter.baseViewModel.getSerializableState
import su.afk.kemonos.ui.presenter.baseViewModel.setSerializableState
import javax.inject.Inject

@HiltViewModel
internal class PikPakViewModel @Inject constructor(
    private val accountRepository: IPikPakAccountRepository,
    private val driveRepository: IPikPakDriveRepository,
    private val transfers: IPikPakTransfersRepository,
    private val settingsStore: PikPakSettingsStore,
    private val scheduler: PikPakTransferScheduler,
    private val enqueuer: PikPakTransferEnqueuer,
    private val bulkQueue: IBulkDownloadQueue,
    private val failures: IBulkFailureRepository,
    private val archives: IPostArchiveRepository,
    private val uploads: IPostUploadRepository,
    private val repairUnfinishedUploads: RepairUnfinishedUploads,
    private val navigationManager: NavigationManager,
    savedStateHandle: SavedStateHandle,
    override val errorHandler: IErrorHandlerUseCase,
    override val retryStorage: RetryStorage,
) : BaseViewModel<PikPakState.State, PikPakState.Event, UiEffect>(savedStateHandle) {

    override fun createInitialState(): PikPakState.State =
        savedStateHandle.getSerializableState<PikPakPersistedState>(KEY_STATE)
            ?.let { PikPakState.State(selectedFilter = it.selectedFilter) }
            ?: PikPakState.State()

    override fun saveToSavedState(state: PikPakState.State) {
        savedStateHandle.setSerializableState(
            KEY_STATE,
            PikPakPersistedState(selectedFilter = state.selectedFilter),
        )
    }

    init {
        observeAccount()
        observeSettings()
        observeTransfers()
        observeFailures()
        observePackedArchives()

        /** Строки могли пережить свои воркеры — вернём их в работу при заходе на экран. */
        viewModelScope.launch { enqueuer.resumePending() }
    }

    override fun onEvent(event: PikPakState.Event) {
        when (event) {
            PikPakState.Event.BackClick -> navigationManager.back()

            is PikPakState.Event.SelectFilter -> setState { copy(selectedFilter = event.filter) }
            is PikPakState.Event.SelectSignInMode ->
                setState { copy(signInMode = event.mode, signInError = null) }

            is PikPakState.Event.InputTokenChanged -> setState { copy(inputToken = event.value) }
            is PikPakState.Event.InputLoginChanged -> setState { copy(inputLogin = event.value) }
            is PikPakState.Event.InputPasswordChanged -> setState { copy(inputPassword = event.value) }
            is PikPakState.Event.InputRemoteRootChanged ->
                setState { copy(inputRemoteRoot = event.value) }

            PikPakState.Event.SignIn -> signIn()
            PikPakState.Event.SignOut -> signOut()
            PikPakState.Event.SaveRemoteRoot -> saveRemoteRoot()

            is PikPakState.Event.ToggleEnabled -> updateSettings { setEnabled(event.value) }
            is PikPakState.Event.ToggleKeepLocalCopy -> updateSettings { setKeepLocalCopy(event.value) }
            is PikPakState.Event.ToggleWifiOnly -> updateSettings { setWifiOnly(event.value) }
            is PikPakState.Event.ToggleGroupByCreator ->
                updateSettings { setGroupByCreator(event.value) }

            is PikPakState.Event.ToggleLocalOnly -> updateSettings { setLocalOnly(event.value) }

            is PikPakState.Event.RetryTransfer -> retry(event.id)
            is PikPakState.Event.CancelTransfer -> cancel(event.id)
            is PikPakState.Event.DeleteTransfer -> delete(event.id)
            PikPakState.Event.ClearFinished -> clearFinished()
            PikPakState.Event.CancelAllTransfers -> cancelAllTransfers()
            PikPakState.Event.RetryAllFailed -> retryAllFailed()
            PikPakState.Event.RepairUnfinished -> repairUnfinished()
            PikPakState.Event.ClearFailures -> viewModelScope.launch { failures.clear() }

            PikPakState.Event.ClearPackedArchives -> viewModelScope.launch { archives.clear() }

            PikPakState.Event.RetryPackedArchives -> retryPackedArchives()
        }
    }

    private fun observeAccount() {
        accountRepository.account
            .onEach { account ->
                setState { copy(account = account, isLoading = false) }
                loadQuota(hasAccount = account != null)
            }
            .launchIn(viewModelScope)
    }

    private fun observeSettings() {
        settingsStore.settings
            .onEach { settings ->
                setState {
                    copy(
                        settings = settings,
                        /** Поле правит пользователь: не перетираем то, что он сейчас печатает. */
                        inputRemoteRoot = inputRemoteRoot.ifBlank { settings.remoteRoot },
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    /**
     * Снимает с этих постов отметку «выгружен».
     *
     * Она и мешает: пост с запакованным архивом записан выгруженным, и обход
     * его пропускает. Без отметки следующая загрузка автора возьмёт его заново
     * и попробует нынешний подбор пароля. Сама история распаковки остаётся —
     * по ней потом видно, изменилось ли что-нибудь.
     */
    private fun retryPackedArchives() = viewModelScope.launch {
        val posts = currentState.packedArchives.map { it.postKey }.distinct()

        posts.forEach { key -> runCatching { uploads.forget(key) } }

        android.util.Log.i("KemonosBulk", "packed archives: ${posts.size} posts will be taken again")
    }

    private fun observePackedArchives() {
        archives.observePacked()
            .onEach { items -> setState { copy(packedArchives = items) } }
            .launchIn(viewModelScope)
    }

    private fun observeFailures() {
        failures.observeAll()
            .onEach { items -> setState { copy(failures = items) } }
            .launchIn(viewModelScope)
    }

    /**
     * Экран показывает окно очереди, а не всю её.
     *
     * Строк в очереди сотни тысяч, и список пересобирался на каждое изменение
     * в базе — то есть непрерывно, пока идёт загрузка. Ни показать столько,
     * ни удержать в памяти невозможно.
     */
    private fun observeTransfers() {
        transfers.observeRecent(TRANSFERS_SHOWN)
            .onEach { items -> setState { copy(transfers = items, isLoading = false) } }
            .launchIn(viewModelScope)

        transfers.observeStatusCounts()
            .onEach { counts -> setState { copy(statusCounts = counts) } }
            .launchIn(viewModelScope)
    }

    /** Квота — справочная информация: её недоступность не должна ломать экран. */
    private fun loadQuota(hasAccount: Boolean) {
        if (!hasAccount) {
            setState { copy(quota = null) }
            return
        }
        viewModelScope.launch {
            val quota = runCatching { driveRepository.quota() }.getOrNull()
            setState { copy(quota = quota) }
        }
    }

    private fun signIn() {
        if (!currentState.canSignIn) return
        setState { copy(isSigningIn = true, signInError = null) }

        viewModelScope.launch {
            val result = when (currentState.signInMode) {
                PikPakSignInMode.REFRESH_TOKEN ->
                    accountRepository.signInWithRefreshToken(currentState.inputToken)

                PikPakSignInMode.PASSWORD ->
                    accountRepository.signInWithPassword(
                        username = currentState.inputLogin.trim(),
                        password = currentState.inputPassword,
                    )
            }

            when (result) {
                is PikPakSignInResult.Success -> setState {
                    copy(
                        isSigningIn = false,
                        signInError = null,
                        inputToken = "",
                        inputPassword = "",
                    )
                }

                is PikPakSignInResult.InvalidCredentials -> setState {
                    copy(isSigningIn = false, signInError = PikPakSignInError.INVALID_CREDENTIALS)
                }

                PikPakSignInResult.CaptchaRequired -> setState {
                    copy(isSigningIn = false, signInError = PikPakSignInError.CAPTCHA_REQUIRED)
                }

                is PikPakSignInResult.Failure -> setState {
                    copy(isSigningIn = false, signInError = PikPakSignInError.UNKNOWN)
                }
            }
        }
    }

    private fun signOut() {
        viewModelScope.launch {
            /** Незавершённые переносы без сессии всё равно не поедут. */
            scheduler.cancelAll()
            accountRepository.signOut()
            setState { copy(quota = null) }
        }
    }

    private fun saveRemoteRoot() {
        val value = currentState.inputRemoteRoot
        viewModelScope.launch { settingsStore.setRemoteRoot(value) }
    }

    private fun updateSettings(block: suspend PikPakSettingsStore.() -> Unit) {
        viewModelScope.launch { settingsStore.block() }
    }

    private fun retry(id: String) {
        viewModelScope.launch {
            transfers.updateStatus(id, PikPakTransferStatus.QUEUED, errorMessage = null)
            /** Уникальная работа с политикой KEEP: старую надо снять, иначе новая не встанет. */
            scheduler.cancel(id)
            scheduler.schedule(id)
        }
    }

    private fun cancel(id: String) {
        viewModelScope.launch {
            scheduler.cancel(id)
            transfers.updateStatus(id, PikPakTransferStatus.CANCELED)
        }
    }

    private fun delete(id: String) {
        viewModelScope.launch {
            scheduler.cancel(id)
            transfers.delete(id)
        }
    }

    private fun clearFinished() {
        viewModelScope.launch {
            transfers.deleteByStatus(
                setOf(
                    PikPakTransferStatus.DONE,
                    PikPakTransferStatus.CANCELED,
                )
            )
        }
    }

    /**
     * Снимает всю незавершённую очередь.
     *
     * Перенос всех постов автора ставит сотни задач: отменять их по
     * одной нереалистично. Уже завершённые не трогаем.
     */
    /**
     * Останавливает всё, что сейчас идёт.
     *
     * Не только переносы: файлы качает стадия подготовки, а авторов подаёт
     * очередь. Отменив одни переносы, пользователь видел бы, что загрузка
     * продолжается — подготовка ставила бы новые задачи взамен снятых.
     */
    private fun cancelAllTransfers() {
        viewModelScope.launch {
            bulkQueue.clear()
            enqueuer.cancelAll()
        }
    }

    private fun retryAllFailed() {
        viewModelScope.launch {
            /** Спрашиваем базу: провалившиеся могли не попасть в показанное окно. */
            val failed = transfers.byStatus(setOf(PikPakTransferStatus.FAILED)).map { it.id }
            if (failed.isEmpty()) return@launch

            failed.forEach { id ->
                transfers.updateStatus(id, PikPakTransferStatus.QUEUED, errorMessage = null)
                scheduler.cancel(id)
                scheduler.schedule(id)
            }
        }
    }

    /**
     * Убирает из облака и из очереди записи, за которыми не стоит файла.
     *
     * После этого массовая загрузка автора соберёт эти посты заново: всё
     * остальное она пропустит, потому что там файлы на месте.
     */
    private fun repairUnfinished() {
        viewModelScope.launch {
            setState { copy(isLoading = true) }

            val result = runCatching {
                repairUnfinishedUploads(transfers.byStatus(setOf(PikPakTransferStatus.DONE)))
            }

            setState { copy(isLoading = false) }

            result
                .onSuccess {
                    android.util.Log.i(
                        "PikPakDrive",
                        "repair done folders=${it.checkedFolders} removed=${it.removed}",
                    )
                }
                .onFailure { android.util.Log.w("PikPakDrive", "repair failed", it) }
        }
    }

    private companion object {
        const val AUDIT_ATTEMPTS = 3
        const val AUDIT_RETRY_DELAY_MS = 1_500L

        /** Сколько задач показывает экран: остальное описывают счётчики. */
        const val TRANSFERS_SHOWN = 300
    }
}

private const val KEY_STATE = "pikpak_state"
