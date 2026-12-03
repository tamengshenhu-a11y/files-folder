package su.afk.kemonos.browseextract.extract

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import su.afk.kemonos.browseextract.files.NaturalOrder
import su.afk.kemonos.browseextract.ui.EmptyNote
import su.afk.kemonos.browseextract.ui.Numeric
import su.afk.kemonos.browseextract.ui.formatDate
import su.afk.kemonos.ui.scroll.rememberRememberedListState

/** Passwords written down per creator: check, add by hand, or remove. */
@Composable
fun PasswordBookScreen(vm: ExtractViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val book by vm.passwords.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.statusBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp, top = 4.dp)) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "解凍に戻る") }
                    Text("作者ごとのパスワード", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { adding = "" }) { Icon(Icons.Default.Add, "パスワードを追加") }
                }
                Text(
                    "解凍できたパスワードはここに残り、同じ作者の次のアーカイブで最初に試されます。端末の中だけに保存します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        if (book.isEmpty()) {
            EmptyNote(
                title = "まだ記録はありません",
                body = "パスワード付きのアーカイブを解凍すると、使ったパスワードがその作者の分として記録されます。右上の＋から先に登録しておくこともできます。",
            )
        } else {
            LazyColumn(state = rememberRememberedListState("passwords", book.values.sumOf { it.size + 1 }), contentPadding = PaddingValues(bottom = 16.dp)) {
                book.keys.sortedWith(NaturalOrder).forEach { creator ->
                    item(key = "c:$creator") {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                creator,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { adding = creator }) { Text("追加") }
                        }
                    }
                    items(book.getValue(creator), key = { "p:$creator:${it.password}" }) { saved ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 20.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(saved.password, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    if (saved.uses > 0) "${saved.uses} 回使用   最後 ${formatDate(saved.lastUsedMs)}" else "手で追加   まだ使っていません",
                                    style = MaterialTheme.typography.bodySmall.merge(Numeric),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { confirm = creator to saved.password }) {
                                Icon(Icons.Default.Delete, "「${saved.password}」を削除")
                            }
                        }
                    }
                }
            }
        }
    }

    adding?.let { preset ->
        AddPasswordDialog(
            preset = preset,
            creators = vm.creators(),
            onAdd = { creator, password ->
                vm.addPassword(creator, password)
                adding = null
            },
            onDismiss = { adding = null },
        )
    }

    confirm?.let { (creator, password) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("パスワードを削除しますか") },
            text = { Text("$creator の「$password」を記録から消します。アーカイブやファイルはそのままです。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.forgetPassword(creator, password)
                    confirm = null
                }) { Text("削除") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun AddPasswordDialog(
    preset: String,
    creators: List<String>,
    onAdd: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var creator by remember { mutableStateOf(preset) }
    var password by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("パスワードを追加") },
        text = {
            Column {
                androidx.compose.foundation.layout.Box {
                    /** A paste keeps its line breaks even in a one-line field: only its first line is the name. */
                    val known = creators.isEmpty() || creator.isBlank() ||
                        creators.any { PasswordBook.matchKey(it) == PasswordBook.matchKey(creator) }
                    OutlinedTextField(
                        value = creator,
                        onValueChange = { creator = if (it.contains('\n') || it.contains('\r')) PasswordBook.cleanCreator(it) else it },
                        label = { Text("作者フォルダ名") },
                        singleLine = true,
                        supportingText = if (known) null else ({ Text("この名前の作者フォルダはありません。「選ぶ」から選ぶと確実です") }),
                        trailingIcon = {
                            if (creators.isNotEmpty()) TextButton(onClick = { menu = true }) { Text("選ぶ") }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        creators.forEach { name ->
                            DropdownMenuItem(text = { Text(name) }, onClick = {
                                creator = name
                                menu = false
                            })
                        }
                    }
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = if (it.contains('\n') || it.contains('\r')) PasswordBook.cleanPassword(it) else it },
                    label = { Text("パスワード") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onAdd(PasswordBook.cleanCreator(creator), PasswordBook.cleanPassword(password)) },
                enabled = PasswordBook.cleanCreator(creator).isNotEmpty() && PasswordBook.cleanPassword(password).isNotEmpty(),
            ) {
                Text("追加")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}
