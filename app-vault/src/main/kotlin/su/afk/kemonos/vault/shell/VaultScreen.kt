package su.afk.kemonos.vault.shell

import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import su.afk.kemonos.vault.crypto.PassphraseWrap
import su.afk.kemonos.vault.drive.DriveAuthProblem
import su.afk.kemonos.vault.drive.DriveAuthorization
import su.afk.kemonos.vault.drive.GoogleDriveTokens
import su.afk.kemonos.vault.store.UploadProgress
import su.afk.kemonos.vault.store.VaultCache
import su.afk.kemonos.vault.store.VaultIndex
import su.afk.kemonos.vault.store.VaultSession
import su.afk.kemonos.vault.store.VaultStatus
import su.afk.kemonos.vault.store.VaultUploader
import su.afk.kemonos.vault.ui.formatSize
import javax.inject.Inject

@HiltViewModel
class VaultViewModel @Inject constructor(
    val session: VaultSession,
    private val tokens: GoogleDriveTokens,
    private val index: VaultIndex,
    private val cache: VaultCache,
    private val uploader: VaultUploader,
) : ViewModel() {

    val status: StateFlow<VaultStatus> = session.status
    val consent = session.consent
    val upload: StateFlow<UploadProgress> = uploader.progress
    val sync = index.sync

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _cacheUsed = MutableStateFlow(0L)
    val cacheUsed: StateFlow<Long> = _cacheUsed.asStateFlow()

    val registration get() = tokens.registration()

    init {
        if (session.account != null && !session.isReady) probe()
        uploader.refreshCounts()
        _cacheUsed.value = cache.usedBytes()
    }

    fun probe() {
        viewModelScope.launch { session.probe() }
    }

    fun chooseAccount(email: String) {
        session.setAccount(email)
        probe()
    }

    val legacyConsent = session.legacyConsent

    /** Google's screen came back: the answer is read, then the vault looked for again. */
    fun onConsent(data: Intent?) {
        session.consentShown()
        when (val result = tokens.fromScreen(data)) {
            is DriveAuthorization.Granted -> probe()
            is DriveAuthorization.Failed -> afterScreenFailed(result.problem, result.detail)
            is DriveAuthorization.NeedsScreen -> probe()
        }
    }

    /**
     * Google's screen closed with no answer. When the app is not registered
     * with Google it does so at once, before anyone could tap anything, so
     * the reason is asked for instead of taking it as "no".
     */
    fun consentCancelled() {
        session.consentShown()
        afterScreenFailed(DriveAuthProblem.CANCELLED, "閉じられました")
    }

    private fun afterScreenFailed(problem: DriveAuthProblem, detail: String) {
        viewModelScope.launch {
            _message.value = session.afterScreenFailed(problem, detail)
        }
    }

    /** Play services' older consent screen came back. */
    fun onLegacyConsent(ok: Boolean) {
        session.legacyConsentShown()
        if (ok) probe() else _message.value = "Google ドライブへのアクセスを許可すると保管庫を使えます。"
    }

    fun create(passphrase: String, again: String) {
        PassphraseWrap.problemWith(passphrase)?.let { _message.value = it; return }
        if (passphrase != again) {
            _message.value = "確認用のパスフレーズが一致しません"
            return
        }
        run {
            session.create(passphrase.toCharArray()).fold(
                onSuccess = { _message.value = "保管庫を作りました。パスフレーズは忘れないよう控えてください（再発行できません）。" },
                onFailure = { _message.value = "作れませんでした: ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }

    fun unlock(passphrase: String) = run {
        session.unlock(passphrase.toCharArray()).fold(
            onSuccess = { ok -> _message.value = if (ok) "保管庫を開きました" else "パスフレーズが違います" },
            onFailure = { _message.value = "開けませんでした: ${it.message ?: it.javaClass.simpleName}" },
        )
    }

    fun changePassphrase(current: String, next: String, again: String) {
        PassphraseWrap.problemWith(next)?.let { _message.value = it; return }
        if (next != again) {
            _message.value = "確認用のパスフレーズが一致しません"
            return
        }
        run {
            session.changePassphrase(current.toCharArray(), next.toCharArray()).fold(
                onSuccess = { ok -> _message.value = if (ok) "パスフレーズを変えました（中のファイルはそのままです）" else "今のパスフレーズが違います" },
                onFailure = { _message.value = "変えられませんでした: ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }

    fun lockHere() {
        session.lockHere()
        _message.value = "この端末から鍵を消しました。もう一度パスフレーズを入れると開けます。"
    }

    fun refresh() {
        viewModelScope.launch { index.refresh() }
    }

    fun uploadNow() = uploader.kick()

    fun setCacheLimit(bytes: Long) {
        cache.limitBytes = bytes
        _cacheUsed.value = cache.usedBytes()
    }

    fun clearCache() {
        cache.clear()
        _cacheUsed.value = cache.usedBytes()
    }

    val cacheLimit: Long get() = cache.limitBytes

    fun dismissMessage() {
        _message.value = null
    }

    private fun run(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                _busy.value = false
            }
        }
    }
}

/**
 * The vault: which Google account, its passphrase, and what waits to go up.
 *
 * Shown instead of a menu until the vault is open on this phone, and from the
 * key button of Browse afterwards.
 */
@Composable
fun VaultScreen(vm: VaultViewModel, onClose: (() -> Unit)? = null) {
    val status by vm.status.collectAsStateWithLifecycle()
    val consent by vm.consent.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val upload by vm.upload.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val cacheUsed by vm.cacheUsed.collectAsStateWithLifecycle()

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let(vm::chooseAccount)
    }
    val googleScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK || result.data != null) vm.onConsent(result.data) else vm.consentCancelled()
    }
    LaunchedEffect(consent) {
        consent?.let { googleScreen.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }
    val legacyConsent by vm.legacyConsent.collectAsStateWithLifecycle()
    val legacyScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vm.onLegacyConsent(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(legacyConsent) {
        legacyConsent?.let { legacyScreen.launch(it) }
    }
    fun pickAccount() = chooser.launch(
        AccountManager.newChooseAccountIntent(null, null, arrayOf(GoogleDriveTokens.GOOGLE_ACCOUNT_TYPE), null, null, null, null),
    )

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") }
            Text("Google ドライブの保管庫", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "ダウンロードしたファイルは端末に残さず、必ずこの端末で暗号化してから Google ドライブの「${VaultSession.ROOT_NAME}」フォルダへ保存します。" +
                "中身・ファイル名・フォルダ名・サイズ・日付・サムネイルはすべて暗号化され、ドライブ上では読めません。" +
                "閲覧はこのアプリだけで、端末の中で復号して表示します。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        message?.let {
            Card {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::dismissMessage) { Text("閉じる") }
                }
            }
        }

        when (val s = status) {
            VaultStatus.NoAccount -> Step("1. Google アカウントを選ぶ", "保管庫を置く Google アカウントを選んでください。アプリは自分が作ったファイルにだけアクセスします（drive.file）。") {
                Button(onClick = ::pickAccount) { Text("アカウントを選ぶ") }
            }
            is VaultStatus.Checking -> Step("確認中", "${s.account} のドライブで保管庫を探しています…") { CircularProgressIndicator() }
            is VaultStatus.NeedsConsent -> {
                Step("2. ドライブへのアクセスを許可", "${s.account} の Google ドライブに、このアプリが作るファイルだけを置く許可が必要です。") {
                    Button(onClick = vm::probe) { Text("許可の画面を開く") }
                    TextButton(onClick = ::pickAccount) { Text("別のアカウントにする") }
                }
                Registration(
                    vm.registration,
                    "許可の画面がすぐ閉じるときは、Google Cloud にこのアプリがまだ登録されていないか、登録した SHA-1 がこの APK の署名と違います。",
                )
            }
            is VaultStatus.NotRegistered -> {
                Step(
                    "Google にこのアプリが登録されていません",
                    "下の値で Google Cloud にこのアプリを登録してから、もう一度試してください。\n詳細: ${s.detail}",
                ) {
                    Button(onClick = vm::probe) { Text("もう一度試す") }
                    TextButton(onClick = ::pickAccount) { Text("別のアカウントにする") }
                }
                Registration(vm.registration, null)
            }
            is VaultStatus.Missing -> CreateVault(s.account, busy, onCreate = vm::create, onOther = ::pickAccount)
            is VaultStatus.Locked -> UnlockVault(s.account, busy, onUnlock = vm::unlock, onOther = ::pickAccount)
            is VaultStatus.Failed -> Step("保管庫に届きません", "${s.account}: ${s.message}") {
                Button(onClick = vm::probe) { Text("もう一度試す") }
                TextButton(onClick = ::pickAccount) { Text("別のアカウントにする") }
            }
            is VaultStatus.Ready -> ReadyVault(s, vm, busy, upload, sync.running, cacheUsed, onOther = ::pickAccount)
        }
    }
}

/**
 * What Google Cloud needs to know this app: its package and the SHA-1 of the
 * key this APK is signed with. An OAuth client registered for another key
 * (another build) does not count.
 */
@Composable
private fun Registration(reg: su.afk.kemonos.vault.drive.DriveRegistration, lead: String?) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val text = "パッケージ名: ${reg.packageName}\nSHA-1: ${reg.sha1 ?: "（読めませんでした）"}"
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Google Cloud への登録", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            lead?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(text, style = MaterialTheme.typography.bodyMedium, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            Text(
                "1. Google Cloud Console でプロジェクトを作り、Google Drive API を有効にする\n" +
                    "2. OAuth 同意画面を作り、スコープ drive.file を追加する（「テスト」のままなら、使うアカウントをテストユーザーに追加）\n" +
                    "3. 認証情報 → OAuth クライアント ID →「Android」で、上のパッケージ名と SHA-1 を登録する\n" +
                    "登録が反映されるまで数分かかることがあります。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }) { Text("値をコピー") }
        }
    }
}

@Composable
private fun Step(title: String, body: String, actions: @Composable () -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
private fun PassField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CreateVault(account: String, busy: Boolean, onCreate: (String, String) -> Unit, onOther: () -> Unit) {
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    Step(
        "3. 保管庫を作る",
        "$account のドライブに保管庫はまだありません。パスフレーズ（${PassphraseWrap.MIN_LENGTH} 文字以上）を決めてください。" +
            "パスフレーズは鍵を守るためだけに使われ、どこにも送られません。忘れると誰も中身を読めなくなります。",
    ) {}
    PassField(pass, { pass = it }, "パスフレーズ")
    PassField(again, { again = it }, "もう一度")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { onCreate(pass, again) }, enabled = !busy && pass.isNotEmpty()) { Text("保管庫を作る") }
        TextButton(onClick = onOther) { Text("別のアカウントにする") }
        if (busy) CircularProgressIndicator()
    }
}

@Composable
private fun UnlockVault(account: String, busy: Boolean, onUnlock: (String) -> Unit, onOther: () -> Unit) {
    var pass by remember { mutableStateOf("") }
    Step(
        "保管庫を開く",
        "$account のドライブに保管庫があります。この端末で一度パスフレーズを入れると、鍵は端末のキーストアに守られて保存されます。",
    ) {}
    PassField(pass, { pass = it }, "パスフレーズ")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { onUnlock(pass) }, enabled = !busy && pass.isNotEmpty()) { Text("開く") }
        TextButton(onClick = onOther) { Text("別のアカウントにする") }
        if (busy) CircularProgressIndicator()
    }
}

@Composable
private fun ReadyVault(
    status: VaultStatus.Ready,
    vm: VaultViewModel,
    busy: Boolean,
    upload: UploadProgress,
    syncing: Boolean,
    cacheUsed: Long,
    onOther: () -> Unit,
) {
    Step("保管庫は開いています", "アカウント: ${status.account}\n送信待ち: ${upload.waitingFiles} 件（${formatSize(upload.waitingBytes)}）\nこの起動で送信: ${upload.uploaded} 件" +
        (upload.problem?.let { "\n状態: $it" } ?: "")) {
        Button(onClick = vm::uploadNow) { Text("今すぐ送信") }
        OutlinedButton(onClick = vm::refresh, enabled = !syncing) { Text(if (syncing) "読み直し中…" else "ドライブから読み直す") }
    }
    Step(
        "端末内のキャッシュ",
        "表示のために取得した暗号化ファイルを端末に残します（暗号化されたまま。表示時にメモリ上で復号）。" +
            "\n使用中: ${formatSize(cacheUsed)} / 上限 ${formatSize(vm.cacheLimit)}",
    ) {
        listOf(512L, 1024L, 4096L).forEach { mb ->
            TextButton(onClick = { vm.setCacheLimit(mb * 1024 * 1024) }) { Text(if (mb >= 1024) "${mb / 1024}GB" else "${mb}MB") }
        }
        TextButton(onClick = vm::clearCache) { Text("消す") }
    }
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    HorizontalDivider()
    Text("パスフレーズを変える", style = MaterialTheme.typography.titleMedium)
    Text(
        "鍵ファイルだけを新しいパスフレーズで包み直します。保存済みのファイルを暗号化し直す必要はありません。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    PassField(current, { current = it }, "今のパスフレーズ")
    PassField(next, { next = it }, "新しいパスフレーズ")
    PassField(again, { again = it }, "新しいパスフレーズ（もう一度）")
    Button(onClick = { vm.changePassphrase(current, next, again) }, enabled = !busy && current.isNotEmpty() && next.isNotEmpty()) { Text("変える") }
    HorizontalDivider()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = vm::lockHere) { Text("この端末で鍵を消す") }
        TextButton(onClick = onOther) { Text("別のアカウントにする") }
    }
    Spacer(Modifier.height(24.dp))
}
