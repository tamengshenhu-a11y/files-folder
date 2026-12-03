package su.afk.kemonos.vault.extract

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.extensionOf
import su.afk.kemonos.vault.ui.EmptyNote
import su.afk.kemonos.vault.ui.FormatTile
import su.afk.kemonos.vault.ui.LocalStatusColors
import su.afk.kemonos.vault.ui.Numeric
import su.afk.kemonos.vault.ui.TileBadge
import su.afk.kemonos.vault.ui.formatDate
import su.afk.kemonos.vault.ui.formatSize
import java.io.File
import su.afk.kemonos.ui.scroll.rememberRememberedListState

private fun ArchiveFilter.label() = when (this) {
    ArchiveFilter.WAITING -> "未解凍"
    ArchiveFilter.LOCKED -> "パスワード必要"
    ArchiveFilter.DONE -> "解凍済み"
    ArchiveFilter.ALL -> "すべて"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExtractScreen(
    state: ExtractState,
    vm: ExtractViewModel,
    onUnpack: (File) -> Unit,
    onGrantAccess: () -> Unit,
) {
    if (state.showBook) {
        PasswordBookScreen(vm = vm, onClose = { vm.showBook(false) })
        return
    }
    var searching by rememberSaveable { mutableStateOf(state.query.isNotEmpty()) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.padding(start = 20.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("解凍", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = {
                        searching = !searching
                        if (!searching) vm.setQuery("")
                    }) {
                        Icon(if (searching) Icons.Default.Close else Icons.Default.Search, contentDescription = "名前で絞り込む")
                    }
                    IconButton(onClick = { vm.showBook(true) }) {
                        Icon(Icons.Default.Key, contentDescription = "作者ごとのパスワード")
                    }
                }
                if (searching) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = vm::setQuery,
                        placeholder = { Text("「${state.editLevel.label}」の名前の一部") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(ArchiveFilter.entries) { filter ->
                        FilterChip(
                            selected = state.filter == filter,
                            onClick = { vm.setFilter(filter) },
                            label = { Text("${filter.label()}  ${state.counts[filter] ?: 0}", style = MaterialTheme.typography.labelMedium.merge(Numeric)) },
                        )
                    }
                }
                su.afk.kemonos.vault.ui.LevelBar(
                    level = state.editLevel,
                    all = state.levels,
                    levels = state.presentLevels,
                    extensions = if (state.editLevel == su.afk.kemonos.vault.files.Level.FILES) state.extensions else emptyList(),
                    onPick = vm::setSort,
                    onToggleExtension = vm::toggleExtension,
                    onClearFilter = vm::clearFilter,
                    onApplyBelow = vm::applyBelow,
                    onReset = vm::resetLevel,
                    onSelectLevel = vm::selectLevel,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        if (!state.open) {
            EmptyNote(title = "保管庫を読み込んでいます", body = "Google ドライブの保管庫を開くと、その中のアーカイブがここに並びます。")
            return@Column
        }

        BulkBar(state, vm)

        Box(Modifier.weight(1f)) {
            if (state.shown.isEmpty() && !state.scanning) {
                EmptyNote(
                    title = when (state.filter) {
                        ArchiveFilter.WAITING -> "解凍を待っているアーカイブはありません"
                        ArchiveFilter.LOCKED -> "パスワード待ちのアーカイブはありません"
                        ArchiveFilter.DONE -> "解凍済みとして残っているアーカイブはありません"
                        ArchiveFilter.ALL -> "アーカイブがありません"
                    },
                    body = "ダウンロードした zip・rar・7z は、ダウンロード後に自動で解凍されてから暗号化して保存されます。" +
                        "パスワードが分からなかったものが保管庫に残り、ここに並びます。",
                )
            } else {
                /** Each filter (and the search) keeps its own place. */
                val listState = rememberRememberedListState(
                    if (state.query.isBlank()) "extract|${state.filter}" else "extract-search",
                    state.groups.sumOf { it.second.size + 1 },
                )
                LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 12.dp)) {
                    state.groups.forEach { (creator, items) ->
                        stickyHeader(key = "h:$creator") {
                            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                                    Text(
                                        creator ?: "作者フォルダの外",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "${items.size} 件",
                                        style = MaterialTheme.typography.bodySmall.merge(Numeric),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        items(items, key = { it.path }) { item ->
                            ArchiveRow(item, onClick = { onUnpack(File(item.path)) })
                        }
                    }
                }
            }
            if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }
}

@Composable
private fun BulkBar(state: ExtractState, vm: ExtractViewModel) {
    val bulk = state.bulk
    val summary = state.summary
    val eligible = state.eligible
    when {
        bulk != null -> Surface(color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${bulk.done + 1} / ${bulk.total}  ${bulk.current}",
                        style = MaterialTheme.typography.bodyMedium.merge(Numeric),
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = vm::cancelBulk) { Text("止める") }
                }
                LinearProgressIndicator(progress = { bulk.done / bulk.total.toFloat() }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp))
            }
        }
        summary != null -> Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        append("${summary.unpacked} 件を解凍しました。")
                        if (summary.locked > 0) append("${summary.locked} 件は記録済みのパスワードでは開けませんでした。")
                        if (summary.failed > 0) append("${summary.failed} 件は解凍できませんでした。")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                )
                TextButton(onClick = vm::dismissSummary) { Text("閉じる") }
            }
        }
        eligible > 1 -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "記録済みのパスワードで開けないものは残ります",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Button(onClick = vm::unpackShown) { Text("$eligible 件をまとめて解凍") }
        }
    }
}

@Composable
private fun ArchiveRow(item: ArchiveItem, onClick: () -> Unit) {
    val status = LocalStatusColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FormatTile(
            file = null,
            extension = extensionOf(item.name),
            family = FormatFamily.ARCHIVE,
            isDirectory = false,
            size = 48.dp,
            badge = when (item.status) {
                ArchiveStatus.LOCKED -> TileBadge.LOCKED
                ArchiveStatus.DONE -> TileBadge.DONE
                else -> TileBadge.NONE
            },
        )
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                item.folder,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Row(Modifier.padding(top = 2.dp)) {
                val (label, color) = when (item.status) {
                    ArchiveStatus.CHECKING -> "確認中" to MaterialTheme.colorScheme.onSurfaceVariant
                    ArchiveStatus.OPEN -> "パスワードなし" to MaterialTheme.colorScheme.onSurfaceVariant
                    ArchiveStatus.LOCKED -> "パスワード必要" to status.locked
                    ArchiveStatus.DONE -> "解凍済み" to status.done
                    ArchiveStatus.UNSUPPORTED -> "RAR5 は未対応" to status.muted
                    ArchiveStatus.UNREADABLE -> "読み取れません" to MaterialTheme.colorScheme.error
                }
                Text(label, style = MaterialTheme.typography.labelMedium, color = color, modifier = Modifier.weight(1f))
                Text(
                    "${formatDate(item.modified)}   ${formatSize(item.size)}",
                    style = MaterialTheme.typography.bodySmall.merge(Numeric),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
