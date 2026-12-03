package su.afk.kemonos.browseextract.drive

import android.accounts.AccountManager
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import su.afk.kemonos.browseextract.ui.AppTheme
import su.afk.kemonos.pawchive.drive.DriveAccountMode
import su.afk.kemonos.pawchive.drive.DriveCreatorRule
import su.afk.kemonos.pawchive.drive.DriveRefText
import su.afk.kemonos.pawchive.drive.DriveRef
import su.afk.kemonos.pawchive.drive.PawDriveAccountsScreen
import su.afk.kemonos.pawchive.drive.PendingReason
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.ui.scroll.rememberRememberedScrollState

/**
 * Google accounts for Drive links: the question about links waiting for an
 * account, and the settings behind it.
 *
 * Its own activity, so the notification, the Download menu and the Pawchive
 * settings can all open it, and Android's account chooser and Google's
 * confirmation screen return here.
 */
@AndroidEntryPoint
class DriveAccountsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val prompt = intent.getBooleanExtra(EXTRA_PROMPT, false)
        setContent { AppTheme { DriveAccountsScreen(startWithPrompt = prompt, onBack = ::finish) } }
    }

    companion object {
        const val EXTRA_PROMPT = "prompt"

        fun intent(context: Context, prompt: Boolean): Intent =
            Intent(context, DriveAccountsActivity::class.java).putExtra(EXTRA_PROMPT, prompt)
    }
}

/** Lets the Pawchive settings and notification open this screen. */
@Singleton
class AppDriveAccountsScreen @Inject constructor() : PawDriveAccountsScreen {
    override fun intent(context: Context, prompt: Boolean): Intent = DriveAccountsActivity.intent(context, prompt)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DriveAccountsScreen(startWithPrompt: Boolean, onBack: () -> Unit) {
    val vm: DriveAccountsViewModel = hiltViewModel()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val screen by vm.screens.collectAsStateWithLifecycle()
    val context = LocalContext.current

    /** Google's own confirmation screen. */
    val googleScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK || result.data != null) vm.onScreenResult(result.data) else vm.cancelScreen()
    }
    LaunchedEffect(screen) {
        val (pending, _) = screen ?: return@LaunchedEffect
        vm.screenShown()
        googleScreen.launch(IntentSenderRequest.Builder(pending).build())
    }

    /** Android's account chooser: only the chosen account becomes visible to the app. */
    var addFor by remember { mutableStateOf<((String) -> Unit)?>(null) }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        val then = addFor
        addFor = null
        if (result.resultCode == Activity.RESULT_OK && !email.isNullOrBlank()) then?.invoke(email)
    }
    val chooseAccount = { then: (String) -> Unit ->
        addFor = then
        chooser.launch(
            AccountManager.newChooseAccountIntent(null, null, arrayOf(GoogleDriveTokens.GOOGLE_ACCOUNT_TYPE), null, null, null, null),
        )
    }

    var promptOpen by rememberSaveable { mutableStateOf(startWithPrompt) }
    /** Nothing left to ask: the question closes, and does not pop up by itself when new links arrive. */
    LaunchedEffect(ui.pending.isEmpty()) { if (ui.pending.isEmpty()) promptOpen = false }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Google ドライブのアカウント") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberRememberedScrollState("drive-accounts")).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ui.message?.let { MessageCard(it, onClose = vm::clearMessage) }

            if (ui.pending.isNotEmpty()) {
                Section("確認待ちのリンク") {
                    Text(
                        "ログインしないと開けない Google ドライブのリンクが ${ui.pending.sumOf { it.links.size }} 件あります。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    ui.pending.forEach { group ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(group.creatorName, style = MaterialTheme.typography.titleSmall)
                                Text(reasonLine(group), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Button(onClick = { promptOpen = true }) { Text("確認する") }
                }
            }

            Section("ログインが必要なリンクのとき") {
                ModeRow(ui.settings.mode, DriveAccountMode.ASK, "毎回確認する", "どのアカウントで落とすか、ここで尋ねます。答えはクリエイターごとに覚えられます。", vm::setMode)
                ModeRow(ui.settings.mode, DriveAccountMode.AUTO, "確認せずにアカウントを使う", "クリエイターのアカウント、なければ既定のアカウント、開けなければほかのアカウントを順に試します。開けたアカウントはそのクリエイター用に覚えます。", vm::setMode)
                ModeRow(ui.settings.mode, DriveAccountMode.NEVER, "アカウントを使わない", "ログインが必要なリンクは落としません。", vm::setMode)
            }

            Section("アカウント") {
                if (ui.settings.accounts.isEmpty()) {
                    Text("まだありません。追加すると、ログインが必要なリンクをそのアカウントで落とせます。", style = MaterialTheme.typography.bodyMedium)
                }
                ui.settings.accounts.forEach { email ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = ui.settings.defaultAccount == email, onClick = { vm.setDefault(email) })
                        Column(Modifier.weight(1f)) {
                            Text(email, style = MaterialTheme.typography.bodyMedium)
                            if (ui.settings.defaultAccount == email) {
                                Text("既定", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        IconButton(onClick = { vm.removeAccount(email) }) { Icon(Icons.Default.Delete, contentDescription = "$email を外す") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { chooseAccount { email -> vm.addAccount(email) } }, enabled = ui.working == null) {
                        Text("アカウントを追加")
                    }
                    if (ui.working != null) {
                        Spacer(Modifier.width(12.dp))
                        CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(ui.working.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    "パスワードはこのアプリには渡りません。Google の画面で一度確認すると、以後は Google Play 開発者サービスがこのアプリに読み取り専用の許可を出します。外したアカウントの許可は Google アカウントの「サードパーティ製のアプリとサービス」から取り消せます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("クリエイターごとのアカウント") {
                if (ui.settings.rules.isEmpty()) {
                    Text("まだありません。確認のときに「このクリエイターでは次からも使う」を選ぶと、ここに並びます。", style = MaterialTheme.typography.bodyMedium)
                }
                ui.settings.rules.entries.sortedBy { it.value.creatorName.lowercase() }.forEach { (key, rule) ->
                    RuleRow(
                        rule = rule,
                        accounts = ui.settings.accounts,
                        onChange = { vm.setRule(key, it) },
                        onRemove = { vm.removeRule(key) },
                    )
                }
            }

            Section("準備(最初の一度だけ)") {
                Text(
                    "Google のログインは、Google Cloud にこのアプリを登録しないと使えません(公開リンクはログインなしで落とせます)。Google Cloud Console で次を行ってください。\n" +
                        "1. プロジェクトを作り、Google Drive API を有効にする\n" +
                        "2. OAuth 同意画面を作る(テストなら使うアカウントをテストユーザーに追加)\n" +
                        "3. 認証情報で「OAuth クライアント ID」→「Android」を作り、下のパッケージ名と SHA-1 を入れる",
                    style = MaterialTheme.typography.bodySmall,
                )
                CopyRow(context, "パッケージ名", ui.registration.packageName)
                CopyRow(context, "SHA-1", ui.registration.sha1 ?: "読み取れませんでした")
                CopyRow(context, "スコープ", GoogleDriveTokens.DRIVE_READONLY)
                if (ui.problem != null) {
                    Text(
                        if (ui.problem == DriveAuthProblem.NOT_REGISTERED) "いまは登録が確認できていません。" else "この端末では Google Play 開発者サービスが使えません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }

    val group = ui.pending.firstOrNull()
    if (promptOpen && group != null) {
        run {
            PromptDialog(
                group = group,
                accounts = ui.settings.accountsInOrder(),
                working = ui.working,
                onUse = { email, remember -> vm.useAccount(group, email, remember) },
                onAdd = { remember -> chooseAccount { email -> vm.useAccount(group, email, remember) } },
                onSkip = { remember -> vm.skip(group, remember) },
                onLater = { promptOpen = false },
            )
        }
    }
}

private fun reasonLine(group: PendingGroup): String {
    val reasons = group.links.groupBy { it.reason }
    return reasons.entries.joinToString(" / ") { (reason, links) ->
        val who = links.firstNotNullOfOrNull { it.account }
        when (reason) {
            PendingReason.NEEDS_ACCOUNT -> "ログインが必要 ${links.size} 件"
            PendingReason.NO_ACCESS -> "${who ?: "アカウント"} では開けない ${links.size} 件"
            PendingReason.CONFIRM -> "${who ?: "アカウント"} の確認が必要 ${links.size} 件"
            PendingReason.UNAVAILABLE -> "Google のログインが使えない ${links.size} 件"
        }
    }
}

@Composable
private fun PromptDialog(
    group: PendingGroup,
    accounts: List<String>,
    working: String?,
    onUse: (String, Boolean) -> Unit,
    onAdd: (Boolean) -> Unit,
    onSkip: (Boolean) -> Unit,
    onLater: () -> Unit,
) {
    val tried = group.links.firstNotNullOfOrNull { it.account }
    var chosen by remember(group.creatorKey, accounts) {
        mutableStateOf(accounts.firstOrNull { it != tried } ?: accounts.firstOrNull())
    }
    var remember by remember(group.creatorKey) { mutableStateOf(true) }
    val folders = group.links.count { DriveRefText.decode(it.ref) is DriveRef.Folder }
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text("Google アカウントが必要です") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${group.creatorName} の投稿にある Google ドライブのリンク ${group.links.size} 件" +
                        (if (folders > 0) "(うちフォルダ $folders 件)" else "") +
                        "は、ログインしないと開けません。どのアカウントで落としますか。",
                )
                group.links.take(3).forEach { link ->
                    Text(
                        "・" + (link.postTitle?.takeIf { it.isNotBlank() } ?: "投稿 ${link.postId}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (tried != null) {
                    Text(
                        when (group.links.first().reason) {
                            PendingReason.CONFIRM -> "$tried は Google での確認がまだです。"
                            PendingReason.UNAVAILABLE -> "この端末では Google のログインを使えませんでした。"
                            else -> "$tried では開けませんでした。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                accounts.forEach { email ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = chosen == email, onClick = { chosen = email }, role = Role.RadioButton),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = chosen == email, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(email)
                    }
                }
                TextButton(onClick = { onAdd(remember) }, enabled = working == null) { Text("別のアカウントを追加して使う") }
                Row(
                    Modifier.fillMaxWidth().clickable { remember = !remember },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = remember, onCheckedChange = { remember = it })
                    Text("このクリエイターでは次からも同じにする(確認しない)", style = MaterialTheme.typography.bodySmall)
                }
                if (working != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("$working を確認しています…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { chosen?.let { onUse(it, remember) } },
                enabled = chosen != null && working == null,
            ) { Text("このアカウントで落とす") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSkip(remember) }, enabled = working == null) { Text("落とさない") }
                TextButton(onClick = onLater) { Text("あとで") }
            }
        },
    )
}

@Composable
private fun ModeRow(current: DriveAccountMode, mode: DriveAccountMode, title: String, body: String, onPick: (DriveAccountMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = current == mode, onClick = { onPick(mode) }, role = Role.RadioButton),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = current == mode, onClick = null, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RuleRow(rule: DriveCreatorRule, accounts: List<String>, onChange: (DriveCreatorRule) -> Unit, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(rule.creatorName, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { open = true }) { Text(rule.account ?: "落とさない") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                accounts.forEach { email ->
                    DropdownMenuItem(text = { Text(email) }, onClick = {
                        open = false
                        onChange(rule.copy(account = email))
                    })
                }
                DropdownMenuItem(text = { Text("落とさない") }, onClick = {
                    open = false
                    onChange(rule.copy(account = null))
                })
            }
        }
        IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, contentDescription = "${rule.creatorName} の設定を消す") }
    }
}

@Composable
private fun CopyRow(context: Context, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        }
        IconButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))
        }) { Icon(Icons.Default.ContentCopy, contentDescription = "$label をコピー") }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun MessageCard(text: String, onClose: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("閉じる") }
        }
    }
}
