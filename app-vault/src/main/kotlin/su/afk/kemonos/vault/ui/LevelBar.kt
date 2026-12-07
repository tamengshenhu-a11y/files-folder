package su.afk.kemonos.vault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.key
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.FilterAltOff
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.SortKey

fun SortKey.label() = when (this) {
    SortKey.NAME -> "名前"
    SortKey.ADDED -> "追加日"
    SortKey.SIZE -> "サイズ"
    SortKey.FORMAT -> "形式"
}

fun directionLabel(key: SortKey, ascending: Boolean) = when (key) {
    SortKey.NAME -> if (ascending) "A→Z" else "Z→A"
    SortKey.ADDED -> if (ascending) "古い順" else "新しい順"
    SortKey.SIZE -> if (ascending) "小さい順" else "大きい順"
    SortKey.FORMAT -> if (ascending) "A→Z" else "Z→A"
}

/** One line about a level's setting, for the overview. */
fun LevelSetting.summary(): String = buildString {
    append(key.label()).append(" ").append(directionLabel(key, ascending))
    if (extensions.isNotEmpty()) append(" / 形式: ").append(extensions.sorted().joinToString(", ") { it.ifEmpty { "なし" } })
    if (query.isNotBlank()) append(" / 名前: 「").append(query.trim()).append("」")
}

/**
 * The sort and filter of the level on screen, the same in every menu.
 *
 * The first chip names the level (作者, 投稿, ファイル …). Its menu shows every
 * level's setting, applies this level's setting to every level below it at
 * once, and resets this level. The setting stays until changed.
 *
 * @param levels levels that exist here, top first.
 * @param extensions formats found at this level, with counts; none hides the format chips.
 * @param onSelectLevel for lists that show several levels at once (Unpack):
 *        which level the chips change.
 * @param trailing a menu's own setting, right of the sort chip (Browse: how a post's zips show).
 *
 * The bar scrolls sideways as a whole when its chips do not fit.
 */
@Composable
fun LevelBar(
    level: Level,
    all: LevelSettings,
    levels: List<Level>,
    extensions: List<Pair<String, Int>>,
    onPick: (SortKey) -> Unit,
    onToggleExtension: (String) -> Unit,
    onClearFilter: () -> Unit,
    onApplyBelow: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    sortKeys: List<SortKey> = SortKey.entries,
    onSelectLevel: ((Level) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val setting = all[level]
    var levelMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val below = levels.filter { it.ordinal > level.ordinal }
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 8.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            AssistChip(
                onClick = { levelMenu = true },
                label = { Text("階層: ${level.label}", fontWeight = FontWeight.SemiBold) },
                leadingIcon = { Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp)) },
            )
            DropdownMenu(expanded = levelMenu, onDismissRequest = { levelMenu = false }) {
                Text(
                    "階層ごとの並び替え・絞り込み",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                levels.forEach { each ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    each.label + if (each == level) "（表示中）" else "",
                                    fontWeight = if (each == level) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(all[each].summary(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        enabled = onSelectLevel != null || each == level,
                        onClick = {
                            onSelectLevel?.invoke(each)
                            levelMenu = false
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("「${level.label}」の設定を下の階層へ一括適用")
                            Text(
                                if (below.isEmpty()) "この下に階層はありません" else below.joinToString("・") { it.label } + " を同じ設定にします",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    enabled = below.isNotEmpty(),
                    onClick = {
                        onApplyBelow()
                        levelMenu = false
                    },
                )
                DropdownMenuItem(
                    text = { Text("「${level.label}」を初期設定に戻す") },
                    enabled = setting != LevelSetting(),
                    onClick = {
                        onReset()
                        levelMenu = false
                    },
                )
            }
        }
        Box(Modifier.padding(start = 6.dp)) {
            FilterChip(
                selected = true,
                onClick = { sortMenu = true },
                label = { Text("${setting.key.label()}  ${directionLabel(setting.key, setting.ascending)}") },
                leadingIcon = {
                    Icon(
                        if (setting.ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                sortKeys.forEach { key ->
                    val current = setting.key == key
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (current) "${key.label()}（${directionLabel(key, !setting.ascending)}にする）" else key.label(),
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            onPick(key)
                            sortMenu = false
                        },
                    )
                }
            }
        }
        trailing?.let { slot -> Box(Modifier.padding(start = 6.dp)) { slot() } }
        if (setting.isFiltered) {
            IconButton(onClick = onClearFilter) {
                Icon(Icons.Default.FilterAltOff, contentDescription = "「${level.label}」の絞り込みを外す", tint = MaterialTheme.colorScheme.primary)
            }
        }
        Row(
            Modifier.padding(start = if (setting.isFiltered) 0.dp else 8.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            /** Formats chosen before that are not here now stay visible, so they can be taken off. */
            val shown = extensions + setting.extensions.filter { ext -> extensions.none { it.first == ext } }.map { it to 0 }
            shown.forEach { (ext, count) ->
                key(ext) {
                    FilterChip(
                        selected = ext in setting.extensions,
                        onClick = { onToggleExtension(ext) },
                        label = { Text("${ext.ifEmpty { "拡張子なし" }}  $count", style = MaterialTheme.typography.labelMedium.merge(Numeric)) },
                    )
                }
            }
        }
    }
}
