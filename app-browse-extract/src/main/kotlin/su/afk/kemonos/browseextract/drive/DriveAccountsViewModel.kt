package su.afk.kemonos.browseextract.drive

import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawDownloadScheduler
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.drive.DriveAccountMode
import su.afk.kemonos.pawchive.drive.DriveAccountSettings
import su.afk.kemonos.pawchive.drive.DriveAccountStore
import su.afk.kemonos.pawchive.drive.DriveCreatorRule
import su.afk.kemonos.pawchive.drive.DriveNotice
import su.afk.kemonos.pawchive.drive.DrivePendingStore
import su.afk.kemonos.pawchive.drive.DriveRetry
import su.afk.kemonos.pawchive.drive.PawDriveDownloads
import su.afk.kemonos.pawchive.drive.PendingDriveLink
import javax.inject.Inject

/** Links of one creator waiting for a Google account decision. */
data class PendingGroup(
    val creatorKey: String,
    val creatorName: String,
    val links: List<PendingDriveLink>,
)

/** What the screen asks Google for, and why: adding an account or downloading with it. */
sealed interface AuthPurpose {
    data object AddAccount : AuthPurpose

    /** Download [group]'s links with the account; [remember] makes it the creator's account. */
    data class Download(val group: PendingGroup, val remember: Boolean) : AuthPurpose
}

data class DriveAccountsUi(
    val settings: DriveAccountSettings = DriveAccountSettings(),
    val pending: List<PendingGroup> = emptyList(),
    val registration: DriveRegistration = DriveRegistration("", null),
    /** An account Google is being asked about right now. */
    val working: String? = null,
    val message: String? = null,
    /** Google could not be asked: the app is not registered, or no Play services. */
    val problem: DriveAuthProblem? = null,
)

/**
 * Google accounts for Drive links that open only after a sign-in.
 *
 * The queue cannot ask anything in the background: links that need an
 * account wait in [DrivePendingStore] and are answered here. An answer can
 * be remembered per creator ([DriveCreatorRule]); then the queue uses it
 * without asking again.
 */
@HiltViewModel
class DriveAccountsViewModel @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val store: DriveAccountStore,
    private val pendingStore: DrivePendingStore,
    private val tokens: GoogleDriveTokens,
    private val drive: PawDriveDownloads,
    private val scheduler: PawDownloadScheduler,
) : ViewModel() {

    private val local = MutableStateFlow(DriveAccountsUi(registration = tokens.registration()))

    val ui: StateFlow<DriveAccountsUi> = combine(local, store.settings, pendingStore.items) { base, settings, items ->
        base.copy(settings = settings, pending = group(items))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, local.value)

    /** Google's own confirmation screen, to be launched by the activity once ([screenShown]). */
    private val _screens = MutableStateFlow<Pair<PendingIntent, Pair<String, AuthPurpose>>?>(null)
    val screens: StateFlow<Pair<PendingIntent, Pair<String, AuthPurpose>>?> = _screens.asStateFlow()

    /** What the screen on display was asked for: survives a rotation, unlike the launch request. */
    private var awaiting: Pair<String, AuthPurpose>? = null

    /** The activity launched Google's screen: do not launch it again after a rotation. */
    fun screenShown() {
        awaiting = _screens.value?.second ?: awaiting
        _screens.value = null
    }

    private fun group(items: List<PendingDriveLink>): List<PendingGroup> =
        items.groupBy { it.creatorKey }
            .map { (key, links) -> PendingGroup(key, links.first().creatorName, links.sortedBy { it.addedAtMs }) }
            .sortedBy { it.links.first().addedAtMs }

    /** An account picked in Android's account chooser: confirm it with Google, then keep it. */
    fun addAccount(email: String) = ask(email, AuthPurpose.AddAccount)

    /** Download a creator's waiting links with [email]. */
    fun useAccount(group: PendingGroup, email: String, remember: Boolean) =
        ask(email, AuthPurpose.Download(group, remember))

    private fun ask(email: String, purpose: AuthPurpose) {
        if (local.value.working != null) return
        local.update { it.copy(working = email, message = null, problem = null) }
        viewModelScope.launch {
            when (val result = tokens.authorize(email)) {
                is DriveAuthorization.Granted -> granted(email, purpose)
                is DriveAuthorization.NeedsScreen -> _screens.value = result.intent to (email to purpose)
                is DriveAuthorization.Failed -> failed(result)
            }
        }
    }

    /** Google's screen came back. */
    fun onScreenResult(data: Intent?) {
        val (email, purpose) = awaiting ?: return
        awaiting = null
        when (val result = tokens.fromScreen(data)) {
            is DriveAuthorization.Granted -> granted(email, purpose)
            is DriveAuthorization.NeedsScreen -> failed(DriveAuthorization.Failed(DriveAuthProblem.OTHER, "asked again"))
            is DriveAuthorization.Failed -> failed(result)
        }
    }

    private fun granted(email: String, purpose: AuthPurpose) {
        store.addAccount(email)
        when (purpose) {
            AuthPurpose.AddAccount -> local.update { it.copy(working = null, message = "$email を追加しました。") }
            is AuthPurpose.Download -> {
                download(purpose.group, email, purpose.remember)
                local.update { it.copy(working = null, message = "${purpose.group.creatorName} のリンクを $email で落とし始めました。") }
            }
        }
    }

    private fun failed(result: DriveAuthorization.Failed) {
        local.update {
            it.copy(
                working = null,
                problem = result.problem.takeIf { p -> p == DriveAuthProblem.NOT_REGISTERED || p == DriveAuthProblem.NO_PLAY_SERVICES },
                message = when (result.problem) {
                    DriveAuthProblem.CANCELLED -> "Google の確認を閉じました。"
                    DriveAuthProblem.ACCOUNT_NOT_ON_DEVICE -> "そのアカウントはこの端末にありません。端末の設定でアカウントを追加するか、別のアカウントを選んでください。"
                    DriveAuthProblem.NOT_REGISTERED -> "Google にこのアプリが登録されていません(下の「準備」を見てください)。"
                    DriveAuthProblem.NO_PLAY_SERVICES -> "この端末では Google Play 開発者サービスが使えません。"
                    DriveAuthProblem.OTHER -> "Google のアカウントを確認できませんでした: ${result.detail}"
                },
            )
        }
    }

    /** The links go to a queue of their own; the files land in their posts' folders. */
    private fun download(group: PendingGroup, email: String, remember: Boolean) {
        if (remember) store.setRule(group.creatorKey, DriveCreatorRule(email, group.creatorName))
        enqueue(group, email)
    }

    /** Try again as decided in the settings (for example after changing the creator's account). */
    fun retry(group: PendingGroup) = enqueue(group, null)

    private fun enqueue(group: PendingGroup, email: String?) {
        val first = group.links.first()
        val path = drive.saveRetry(DriveRetry(account = email, links = group.links))
        /**
         * Out of the waiting list now, so the question moves on to the next
         * creator. A link that still does not open comes back with its new
         * reason ([PawDriveDownloads.collectRetry]).
         */
        pendingStore.remove(group.links.map { it.key })
        scheduler.enqueue(
            PawDownloadRequest(
                service = first.service,
                creatorId = first.creatorId,
                creatorName = first.creatorName,
                postId = null,
                kinds = setOf(PawFileKind.DRIVE),
                drivePath = path,
            ),
        )
        DriveNotice.cancel(appContext)
    }

    /** Do not download these links; with [remember], never ask about this creator again. */
    fun skip(group: PendingGroup, remember: Boolean) {
        if (remember) store.setRule(group.creatorKey, DriveCreatorRule(account = null, creatorName = group.creatorName))
        pendingStore.remove(group.links.map { it.key })
        if (pendingStore.all().isEmpty()) DriveNotice.cancel(appContext)
        local.update { it.copy(message = "${group.creatorName} のリンクは落としません。") }
    }

    fun setMode(mode: DriveAccountMode) = store.setMode(mode)
    fun setDefault(email: String) = store.setDefault(email)
    fun removeAccount(email: String) = store.removeAccount(email)
    fun setRule(key: String, rule: DriveCreatorRule) = store.setRule(key, rule)
    fun removeRule(key: String) = store.removeRule(key)
    fun clearMessage() = local.update { it.copy(message = null) }
    fun cancelScreen() {
        _screens.value = null
        awaiting = null
        local.update { it.copy(working = null) }
    }
}
