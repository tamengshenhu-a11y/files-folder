package su.afk.kemonos.vault.extract

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import su.afk.kemonos.vault.ui.LocalStatusColors
import java.io.File
import su.afk.kemonos.ui.scroll.rememberRememberedScrollState

/**
 * @param rootPath the download root, so paths can be shown from there down.
 * @param onOpenFolder opens a folder in Browse.
 */
@Composable
fun UnpackDialog(
    state: UnpackDialogState,
    rootPath: String,
    onPassword: (String) -> Unit,
    onLayout: (Layout) -> Unit,
    onFlatten: (Boolean) -> Unit,
    onDelete: (Boolean) -> Unit,
    onRename: (Boolean) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpenFolder: (File) -> Unit,
) {
    val phase = state.phase
    val running = phase is UnpackPhase.Running
    val result = (phase as? UnpackPhase.Finished)?.result
    val showForm = phase is UnpackPhase.Ready || result is UnpackResult.NeedsPassword
    /** Browse shows the save folder only: a result outside it (an archive still in Download) is just named. */
    val canOpen = result is UnpackResult.Done && isInside(result.target, rootPath)

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = !running, dismissOnBackPress = !running),
        title = {
            Text(
                state.archive.name,
                /** In full: which archive this is should never be a guess. */
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberRememberedScrollState("unpack-dialog"))) {
                state.creator?.let {
                    Text(
                        "作者フォルダ  $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                when {
                    showForm -> Form(state, rootPath, result as? UnpackResult.NeedsPassword, onPassword, onLayout, onFlatten, onDelete, onRename, onStart)
                    running -> Progress(phase as UnpackPhase.Running)
                    result != null -> Outcome(result, rootPath)
                }
            }
        },
        confirmButton = {
            when {
                showForm -> Button(onClick = onStart, enabled = state.encrypted != null || state.password.isNotBlank()) {
                    Text("解凍する")
                }
                running -> TextButton(onClick = onCancel) { Text("中止") }
                canOpen -> Button(onClick = { onOpenFolder((result as UnpackResult.Done).target) }) { Text("フォルダを開く") }
                else -> TextButton(onClick = onDismiss) { Text("閉じる") }
            }
        },
        dismissButton = {
            when {
                showForm -> TextButton(onClick = onDismiss) { Text("キャンセル") }
                canOpen -> TextButton(onClick = onDismiss) { Text("閉じる") }
                result is UnpackResult.Failed -> TextButton(onClick = onRetry) { Text("設定を変えてやり直す") }
                else -> Unit
            }
        },
    )
}

@Composable
private fun Form(
    state: UnpackDialogState,
    rootPath: String,
    wrong: UnpackResult.NeedsPassword?,
    onPassword: (String) -> Unit,
    onLayout: (Layout) -> Unit,
    onFlatten: (Boolean) -> Unit,
    onDelete: (Boolean) -> Unit,
    onRename: (Boolean) -> Unit,
    onStart: () -> Unit,
) {
    val status = LocalStatusColors.current
    when (state.encrypted) {
        null -> Text(
            "パスワードの有無を確認しています…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        true -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = status.locked, modifier = Modifier.size(18.dp))
            Text(
                "パスワード付きです",
                style = MaterialTheme.typography.bodyMedium,
                color = status.locked,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        false -> Text(
            "パスワードはかかっていません",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (state.encrypted != false) {
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = state.password,
            onValueChange = onPassword,
            label = { Text("パスワード") },
            singleLine = true,
            isError = wrong != null,
            supportingText = {
                Text(
                    when {
                        wrong != null -> "開けませんでした。記録済みのものも含めて ${wrong.tried} 個試しました。"
                        state.saved.isNotEmpty() -> "この作者で記録したパスワードも自動で試します"
                        else -> "開けたパスワードはこの作者の分として記録します"
                    }
                )
            },
            /** No autocorrect: a keyboard "fixing" a password makes it wrong. */
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onStart() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.saved.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.saved.forEach { saved ->
                    SuggestionChip(onClick = { onPassword(saved) }, label = { Text(saved) })
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    Text("解凍先", style = MaterialTheme.typography.titleSmall)
    LayoutChoice(
        selected = state.layout == Layout.SAME_NAME_FOLDER,
        title = "アーカイブと同じ名前のフォルダに",
        detail = destinationHint(state.archive, Layout.SAME_NAME_FOLDER),
        onClick = { onLayout(Layout.SAME_NAME_FOLDER) },
    )
    LayoutChoice(
        selected = state.layout == Layout.BARE,
        title = "むき出しで、アーカイブと同じ場所に",
        detail = destinationHint(state.archive, Layout.BARE),
        onClick = { onLayout(Layout.BARE) },
    )
    Text(
        "中身を包むだけのフォルダはどちらでも外します。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
    )

    Spacer(Modifier.height(8.dp))
    SwitchRow("ファイル名をダウンロードと同じ付け方にする", state.renameLikeDownloads, onRename)
    if (state.renameLikeDownloads) {
        Text(
            "例: ${Unpacker.postPrefixOf(Unpacker.sanitizeSegment(Unpacker.baseName(state.archive)))}_01.png。中のフォルダはなくして 1 か所にまとめ、中のファイルを名前の順(A→Z、数字は数の大きさで)に並べてから 01、02 … と番号を振ります。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    } else {
        /** Download-style names already put everything in one folder, so this only matters without them. */
        SwitchRow("中のフォルダもなくして 1 か所にまとめる", state.flatten, onFlatten)
    }
    SwitchRow("解凍できたらアーカイブを削除する", state.deleteArchive, onDelete)
}

@Composable
private fun LayoutChoice(selected: Boolean, title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            /** Wraps instead of truncating: the folder name at the end is the part that matters. */
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            /** toggleable, not selectable: TalkBack then reads it as an on/off switch. */
            .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun Progress(phase: UnpackPhase.Running) {
    Text(
        when {
            phase.done < 0 -> "Google ドライブから取り出して復号しています… ${phase.total}%"
            phase.total > 0 -> "${phase.done} / ${phase.total} ファイルを書き出し中"
            else -> "パスワードを確かめています…"
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(12.dp))
    if (phase.done < 0) {
        LinearProgressIndicator(progress = { phase.total / 100f }, modifier = Modifier.fillMaxWidth())
    } else if (phase.total > 0) {
        LinearProgressIndicator(progress = { phase.done / phase.total.toFloat() }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Outcome(result: UnpackResult, rootPath: String) {
    when (result) {
        is UnpackResult.Done -> {
            Text(
                buildString {
                    append("${result.written} 個のファイルを書き出しました。")
                    if (result.skipped > 0) append("同じものが既にあった ${result.skipped} 個はそのままです。")
                    if (result.password.isNotEmpty()) append("使ったパスワードは作者ごとに記録しました。")
                    if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(result.target)) append("暗号化して Google ドライブの保管庫へ送ります。")
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                shortPath(result.target, rootPath) + "/",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is UnpackResult.Unsupported -> Text(result.reason, style = MaterialTheme.typography.bodyMedium)
        is UnpackResult.Failed -> Text(
            "解凍できませんでした: ${result.reason}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        is UnpackResult.NeedsPassword -> Unit
    }
}

/**
 * Where the files will land, from the archive's own folder down:
 * "1001/0001_20260301_title_04/" or "1001/". The full path is long and
 * repeats the root and creator, which the dialog already shows.
 */
fun destinationHint(archive: File, layout: Layout): String {
    val target = Unpacker.targetFolder(archive, layout)
    val base = archive.absoluteFile.parentFile?.parentFile ?: return target.absolutePath + "/"
    return target.absolutePath.removePrefix(base.absolutePath).trimStart(File.separatorChar) + "/"
}

/** "/storage/emulated/0/KemonosPawchive/hamu/123" -> "KemonosPawchive/hamu/123". */
/** [file] is [rootPath] or lies below it. */
fun isInside(file: File, rootPath: String): Boolean {
    if (rootPath.isBlank()) return false
    val root = File(rootPath).absoluteFile.normalize().path.trimEnd(File.separatorChar)
    val path = file.absoluteFile.normalize().path
    return path == root || path.startsWith(root + File.separator)
}

fun shortPath(file: File, rootPath: String): String {
    val parent = File(rootPath).parentFile?.absolutePath ?: return file.absolutePath
    return file.absolutePath.removePrefix(parent).trimStart(File.separatorChar)
}
