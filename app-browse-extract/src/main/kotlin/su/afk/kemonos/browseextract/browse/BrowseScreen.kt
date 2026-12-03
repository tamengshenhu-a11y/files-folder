package su.afk.kemonos.browseextract.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import su.afk.kemonos.browseextract.files.EarlierPlace
import su.afk.kemonos.browseextract.files.ViewMode
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterAltOff
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import su.afk.kemonos.browseextract.files.Entry
import su.afk.kemonos.browseextract.files.FormatFamily
import kotlinx.coroutines.flow.debounce
import su.afk.kemonos.ui.scroll.ScrollMemory
import su.afk.kemonos.ui.scroll.ScrollSpot
import su.afk.kemonos.ui.scroll.RememberPosition
import su.afk.kemonos.browseextract.files.SortKey
import su.afk.kemonos.browseextract.ui.AccessNeeded
import su.afk.kemonos.browseextract.ui.EmptyNote
import su.afk.kemonos.browseextract.ui.FormatTile
import su.afk.kemonos.browseextract.ui.Numeric
import su.afk.kemonos.browseextract.ui.TileBadge
import su.afk.kemonos.browseextract.ui.formatDate
import su.afk.kemonos.browseextract.ui.formatSize
import su.afk.kemonos.browseextract.ui.openExternally
import su.afk.kemonos.browseextract.ui.shareFile
import java.io.File
import su.afk.kemonos.ui.scroll.rememberRememberedListState

@Composable
fun BrowseScreen(
    state: BrowseState,
    vm: BrowseViewModel,
    onUnpack: (File) -> Unit,
    onGrantAccess: () -> Unit,
    onAddWallpaperFolder: (String) -> Unit = {},
    /** A PSD or CLIP file tapped: opens in the Edit menu. */
    onEditLayers: (File) -> Unit = {},
) {
    val context = LocalContext.current
    var searching by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = state.viewer == null && state.path.isNotEmpty()) { vm.up() }

    androidx.compose.runtime.CompositionLocalProvider(LocalWallpaperFolderAction provides onAddWallpaperFolder) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.statusBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Breadcrumb(
                        rootName = state.rootName,
                        path = state.path,
                        onGo = vm::goTo,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        searching = !searching
                        if (!searching) vm.setQuery("")
                    }) {
                        Icon(if (searching) Icons.Default.Close else Icons.Default.Search, contentDescription = "名前で絞り込む")
                    }
                    if (state.freeBytes >= 0) {
                        /** Free space of the storage downloads go to: left of the actions, like the folder path's footnote. */
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier
                                .padding(start = 4.dp, end = 2.dp)
                                .semantics(mergeDescendants = true) {},
                        ) {
                            Text(
                                "空き ${formatSize(state.freeBytes)}",
                                style = MaterialTheme.typography.labelMedium.merge(Numeric),
                                color = if (state.totalBytes > 0 && state.freeBytes * 10 < state.totalBytes) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                            if (state.totalBytes > 0) {
                                Text(
                                    "/ ${formatSize(state.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall.merge(Numeric),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                /** What this app's folder takes of the whole storage. */
                                if (state.folderBytes >= 0) {
                                    Text(
                                        "${if (state.atStorageRoot) "保存先" else state.rootName} ${formatSize(state.folderBytes)}" +
                                            " (${usagePercent(state.folderBytes, state.totalBytes)})",
                                        style = MaterialTheme.typography.labelSmall.merge(Numeric),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    if (state.atStorageRoot && state.path.isEmpty()) {
                        IconButton(onClick = vm::openTopChoices) {
                            Icon(Icons.Default.Tune, contentDescription = "表示するフォルダを選ぶ")
                        }
                    }
                    ViewMenu(
                        grid = state.grid,
                        below = state.gridBelow,
                        onChoose = vm::setView,
                        previewReversed = state.previewReversed,
                        onPreviewReversed = vm::setPreviewReversed,
                    )
                }
                if (searching) {
                    OutlinedTextField(
                        value = state.filter.query,
                        onValueChange = vm::setQuery,
                        placeholder = { Text("名前の一部") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                Controls(state, vm)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        if (state.leftInDownloads > 0 && state.hasAccess) {
            Leftovers(count = state.leftInDownloads, onMove = vm::moveLeftovers)
        }
        if (state.earlier.isNotEmpty() && state.hasAccess && state.path.isEmpty()) {
            EarlierFolders(places = state.earlier, saveFolder = state.rootName, onMove = vm::moveEarlier)
        }
        state.notice?.let { notice ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
                    TextButton(onClick = vm::dismissNotice) { Text("閉じる") }
                }
            }
        }

        Box(Modifier.weight(1f)) {
            when {
                !state.hasAccess -> AccessNeeded(rootPath = state.rootPath, onGrant = onGrantAccess)
                state.missingRoot -> EmptyNote(
                    title = "まだ何もダウンロードしていません",
                    body = "ダウンロードメニューで作者を選んで保存すると、${state.rootName} フォルダがここに表示されます。",
                )
                !state.loading && state.entries.isEmpty() && state.atStorageRoot && state.path.isEmpty() -> EmptyNote(
                    title = "ダウンロード先のフォルダがまだありません",
                    body = "ダウンロードした作者のフォルダが、ストレージ直下に作られてここに並びます。" +
                        "前からあるフォルダを出すには、右上の調整ボタンから選んでください。",
                )
                !state.loading && state.entries.isEmpty() -> EmptyNote(
                    title = if (state.filter.isActive) "条件に合うものがありません" else "このフォルダは空です",
                    body = if (state.filter.isActive) "形式や名前の絞り込みを外すと、${state.totalInFolder} 件すべてが表示されます。"
                    else "上の階層に戻るには、戻る操作か左上のフォルダ名を使います。",
                )
                state.grid -> Grid(state, onOpen = { entry -> openEntry(entry, vm, onUnpack, onEditLayers, context) }, onUnpack, context, vm.scrollMemory)
                else -> ListBody(
                    state = state,
                    onOpen = { entry -> openEntry(entry, vm, onUnpack, onEditLayers, context) },
                    onPreview = { folder, file ->
                        when (file.family) {
                            FormatFamily.IMAGE, FormatFamily.GIF -> vm.openPreview(folder.path, file)
                            FormatFamily.ARCHIVE -> onUnpack(File(file.path))
                            else -> openExternally(context, File(file.path))
                        }
                    },
                    onUnpack = onUnpack,
                    context = context,
                    memory = vm.scrollMemory,
                )
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }

    }

    state.topChoices?.let { choices ->
        TopFolderPicker(choices = choices, onToggle = vm::setTopShown, onClose = vm::closeTopChoices)
    }

    state.viewer?.let { viewer ->
        ImageViewer(
            paths = viewer.paths,
            start = viewer.start,
            onClose = vm::closeViewer,
            onOpenExternally = { path -> openExternally(context, File(path), chooser = true) },
            onShare = { path -> shareFile(context, File(path)) },
        )
    }
}

private fun openEntry(
    entry: Entry,
    vm: BrowseViewModel,
    onUnpack: (File) -> Unit,
    onEditLayers: (File) -> Unit,
    context: android.content.Context,
) {
    when {
        entry.isDirectory -> vm.open(entry)
        entry.family == FormatFamily.IMAGE || entry.family == FormatFamily.GIF -> vm.open(entry)
        entry.family == FormatFamily.ARCHIVE -> onUnpack(File(entry.path))
        su.afk.kemonos.browseextract.layers.LayerFiles.isLayeredName(entry.name) -> onEditLayers(File(entry.path))
        else -> openExternally(context, File(entry.path))
    }
}

/** The folder path is the title: tap a part to go back up to it. */
@Composable
private fun Breadcrumb(rootName: String, path: List<String>, onGo: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(path) { scroll.animateScrollTo(scroll.maxValue) }
    Row(
        modifier.horizontalScroll(scroll).padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val parts = listOf(rootName.ifEmpty { "ダウンロード先" }) + path
        parts.forEachIndexed { index, name ->
            val last = index == parts.lastIndex
            if (index > 0) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(18.dp),
                )
            }
            TextButton(onClick = { onGo(index) }, enabled = !last) {
                Text(
                    name,
                    style = if (last) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
                    color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun SortKey.label() = when (this) {
    SortKey.NAME -> "名前"
    SortKey.ADDED -> "追加日"
    SortKey.SIZE -> "サイズ"
    SortKey.FORMAT -> "形式"
}

private fun directionLabel(key: SortKey, ascending: Boolean) = when (key) {
    SortKey.NAME -> if (ascending) "A→Z" else "Z→A"
    SortKey.ADDED -> if (ascending) "古い順" else "新しい順"
    SortKey.SIZE -> if (ascending) "小さい順" else "大きい順"
    SortKey.FORMAT -> if (ascending) "A→Z" else "Z→A"
}

@Composable
private fun Controls(state: BrowseState, vm: BrowseViewModel) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FilterChip(
                selected = true,
                onClick = { menu = true },
                label = { Text("${state.order.key.label()}  ${directionLabel(state.order.key, state.order.ascending)}") },
                leadingIcon = {
                    Icon(
                        if (state.order.ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                SortKey.entries.forEach { key ->
                    val current = state.order.key == key
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (current) "${key.label()}（${directionLabel(key, !state.order.ascending)}にする）" else key.label(),
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            vm.setSort(key)
                            menu = false
                        },
                    )
                }
            }
        }
        /**
         * Outside the scrolling row: an item added at the start of a lazy row
         * lands off-screen, because the row keeps its first visible chip in place.
         */
        if (state.filter.extensions.isNotEmpty()) {
            IconButton(onClick = vm::clearFilter) {
                Icon(Icons.Default.FilterAltOff, contentDescription = "形式の絞り込みを外す", tint = MaterialTheme.colorScheme.primary)
            }
        }
        LazyRow(
            Modifier.padding(start = if (state.filter.extensions.isEmpty()) 8.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(state.extensions, key = { it.first }) { (ext, count) ->
                FilterChip(
                    selected = ext in state.filter.extensions,
                    onClick = { vm.toggleExtension(ext) },
                    label = { Text("${ext.ifEmpty { "拡張子なし" }}  $count", style = MaterialTheme.typography.labelMedium.merge(Numeric)) },
                )
            }
        }
    }
}

@Composable
private fun Leftovers(count: Int, onMove: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Download フォルダに $count 個のファイルが残っています",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onMove) { Text("ここへ移す") }
        }
    }
}

/**
 * Earlier save locations that still hold files: KemonosPawchive, and creator
 * folders saved at the top of storage. The person picks which ones to move.
 */
@Composable
private fun EarlierFolders(places: List<EarlierPlace>, saveFolder: String, onMove: (List<EarlierPlace>) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val total = places.sumOf { it.files }
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "前の保存先 ${places.size} か所に $total 個のファイルがあります",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            )
            TextButton(onClick = { choosing = true }) { Text("$saveFolder へ移す") }
        }
    }
    if (choosing) {
        var chosen by remember(places) { mutableStateOf(places.map { it.from.absolutePath }.toSet()) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("$saveFolder へ移す") },
            text = {
                Column {
                    Text(
                        "選んだフォルダの中身を、フォルダの形のまま /storage/emulated/0/$saveFolder へ移します。" +
                            "同じ作者のフォルダがあれば中に合流します。同じ名前・同じ大きさのファイルは重複として 1 つにまとめ、" +
                            "名前だけ同じ別のファイルは「(2)」を付けて残します。上書きはしません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp), state = rememberRememberedListState("browse-move", places.size)) {
                        items(places, key = { it.from.absolutePath }) { place ->
                            val checked = place.from.absolutePath in chosen
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(value = checked, role = Role.Checkbox, onValueChange = { on ->
                                        chosen = if (on) chosen + place.from.absolutePath else chosen - place.from.absolutePath
                                    })
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Column(Modifier.padding(start = 8.dp)) {
                                    Text(place.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "${place.files} 個   /storage/emulated/0/${place.from.name}",
                                        style = MaterialTheme.typography.bodySmall.merge(Numeric),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        choosing = false
                        onMove(places.filter { it.from.absolutePath in chosen })
                    },
                    enabled = chosen.isNotEmpty(),
                ) { Text("移す") }
            },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text("キャンセル") } },
        )
    }
}

/** Which top-level folders count as download folders. Found ones start checked. */
@Composable
private fun TopFolderPicker(
    choices: List<Pair<String, Boolean>>,
    onToggle: (String, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("表示するフォルダ") },
        text = {
            Column {
                Text(
                    "ストレージ直下のフォルダのうち、ダウンロード先として扱うものを選びます。ダウンロードしたファイルがあるフォルダは最初から選ばれています。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(Modifier.heightIn(max = 420.dp), state = rememberRememberedListState("browse-roots", choices.size)) {
                    items(choices, key = { it.first }) { (name, shown) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .toggleable(value = shown, onValueChange = { onToggle(name, it) }, role = Role.Checkbox)
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = shown, onCheckedChange = null)
                            Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("完了") } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListBody(
    state: BrowseState,
    onOpen: (Entry) -> Unit,
    onPreview: (folder: Entry, file: Entry) -> Unit,
    onUnpack: (File) -> Unit,
    context: android.content.Context,
    memory: ScrollMemory? = null,
) {
    val key = ScrollMemory.folderKey(state.rootPath, state.path, grid = false)
    val listState = androidx.compose.runtime.key(key) { androidx.compose.foundation.lazy.rememberLazyListState() }
    RememberPosition(
        key = key,
        /** After the strips: they make rows taller, and a position put back earlier would land a row off. */
        ready = !state.loading && state.entries.isNotEmpty() && state.previewsReady,
        memory = memory,
        restore = { spot -> listState.scrollToItem(spot.index.coerceIn(0, state.entries.lastIndex), spot.offset) },
        current = { ScrollSpot(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) },
    )
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(vertical = 4.dp)) {
        items(
            state.entries,
            key = { it.path },
            contentType = { if (!it.isDirectory) 1 else if (state.previews.containsKey(it.path)) 2 else 0 },
        ) { entry ->
            var menu by remember { mutableStateOf(false) }
            Column {
            Box {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(onClick = { onOpen(entry) }, onLongClick = { menu = true })
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FormatTile(
                        file = File(entry.path),
                        extension = entry.extension,
                        family = entry.family,
                        isDirectory = entry.isDirectory,
                        size = 52.dp,
                        badge = state.badges[entry.path] ?: TileBadge.NONE,
                    )
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(
                            entry.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            /** MiddleEllipsis only works on one line; on two it clips without a mark. */
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(Modifier.padding(top = 2.dp)) {
                            Text(
                                formatDate(entry.modified),
                                style = MaterialTheme.typography.bodySmall.merge(Numeric),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (entry.isDirectory) "${entry.childCount} 項目   ${formatSize(entry.size)}" else formatSize(entry.size),
                                style = MaterialTheme.typography.bodySmall.merge(Numeric),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                EntryMenu(menu, entry, onDismiss = { menu = false }, onUnpack = onUnpack, context = context)
            }
            state.previews[entry.path]?.let { preview ->
                PreviewStrip(
                    preview = preview,
                    badges = state.badges,
                    onFile = { file -> onPreview(entry, file) },
                    onMore = { onOpen(entry) },
                    /** From the strip's own order: the switch flips a moment before the files do. */
                    memoryKey = ScrollMemory.stripKey(entry.path) + if (preview.reversed) "|r" else "",
                    memory = memory,
                )
            }
            }
        }
    }
}

/**
 * The files lying directly in a folder, under its row: what is inside shows
 * without opening it. Folders that only hold folders get no strip.
 */
@Composable
private fun PreviewStrip(
    preview: FolderPreview,
    badges: Map<String, TileBadge>,
    onFile: (Entry) -> Unit,
    onMore: () -> Unit,
    memoryKey: String? = null,
    memory: ScrollMemory? = null,
) {
    /**
     * One row state per order: a lazy row keeps its first visible file in view
     * across a reorder, so a reused state would open the reversed strip
     * scrolled to its far end.
     */
    val rowState = androidx.compose.runtime.key(memoryKey) { androidx.compose.foundation.lazy.rememberLazyListState() }
    if (memoryKey != null) {
        RememberPosition(
            key = memoryKey,
            ready = preview.files.isNotEmpty(),
            memory = memory,
            restore = { spot -> rowState.scrollToItem(spot.index.coerceIn(0, preview.files.size), spot.offset) },
            current = { ScrollSpot(rowState.firstVisibleItemIndex, rowState.firstVisibleItemScrollOffset) },
        )
    }
    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(preview.files, key = { it.path }, contentType = { 0 }) { file ->
            FormatTile(
                file = File(file.path),
                extension = file.extension,
                family = file.family,
                isDirectory = false,
                size = PREVIEW_TILE,
                badge = badges[file.path] ?: TileBadge.NONE,
                modifier = Modifier
                    .clickable(onClickLabel = "開く") { onFile(file) }
                    .semantics { contentDescription = file.name },
            )
        }
        if (preview.more > 0) {
            item(key = "more", contentType = 1) {
                Box(
                    Modifier
                        .size(PREVIEW_TILE)
                        .clip(RoundedCornerShape(PREVIEW_TILE / 6))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(onClickLabel = "フォルダを開く", onClick = onMore),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "ほか\n${preview.more} 件",
                        style = MaterialTheme.typography.labelLarge.merge(Numeric),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private val PREVIEW_TILE = 88.dp

/** "24%", or "0.3%" below one percent, so a small folder does not read as nothing. */
internal fun usagePercent(part: Long, whole: Long): String {
    if (whole <= 0) return "-"
    val p = part * 100.0 / whole
    return if (p < 1 && part > 0) "%.1f%%".format(p) else "${kotlin.math.round(p).toInt()}%"
}

/**
 * List or tiles. The choice is kept for this folder; the "below" items make
 * it the choice for every folder under this one as well.
 */
@Composable
private fun ViewMenu(
    grid: Boolean,
    below: Boolean,
    onChoose: (ViewMode, Boolean) -> Unit,
    previewReversed: Boolean = false,
    onPreviewReversed: (Boolean) -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                if (grid) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList,
                contentDescription = "表示の切り替え（今は${if (grid) "タイル" else "一覧"}）",
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun Choice(label: String, mode: ViewMode, applyBelow: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector) {
                val current = (mode == ViewMode.GRID) == grid && applyBelow == below
                DropdownMenuItem(
                    text = { Text(label, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal) },
                    leadingIcon = { Icon(icon, contentDescription = null) },
                    trailingIcon = { if (current) Icon(Icons.Default.Check, contentDescription = "選択中") },
                    onClick = {
                        onChoose(mode, applyBelow)
                        open = false
                    },
                )
            }
            Choice("一覧（このフォルダ）", ViewMode.LIST, false, Icons.AutoMirrored.Filled.ViewList)
            Choice("タイル（このフォルダ）", ViewMode.GRID, false, Icons.Default.GridView)
            HorizontalDivider()
            Choice("一覧（ここから下すべて）", ViewMode.LIST, true, Icons.AutoMirrored.Filled.ViewList)
            Choice("タイル（ここから下すべて）", ViewMode.GRID, true, Icons.Default.GridView)
            HorizontalDivider()
            /** Only the strip of files under each folder: the list keeps its order. */
            DropdownMenuItem(
                text = { Text("フォルダ下のファイルを逆順に表示") },
                leadingIcon = { Icon(Icons.Default.SwapHoriz, contentDescription = null) },
                trailingIcon = { if (previewReversed) Icon(Icons.Default.Check, contentDescription = "オン") },
                onClick = {
                    onPreviewReversed(!previewReversed)
                    open = false
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Grid(
    state: BrowseState,
    onOpen: (Entry) -> Unit,
    onUnpack: (File) -> Unit,
    context: android.content.Context,
    memory: ScrollMemory? = null,
) {
    /**
     * Cell size is worked out once for the whole grid, not with a
     * BoxWithConstraints per cell: that would be a subcomposition per item.
     */
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val padding = 10.dp
        val gap = 8.dp
        val columns = ((maxWidth - padding * 2 + gap) / (112.dp + gap)).toInt().coerceAtLeast(2)
        val cell = (maxWidth - padding * 2 - gap * (columns - 1)) / columns
        val key = ScrollMemory.folderKey(state.rootPath, state.path, grid = true)
        val gridState = androidx.compose.runtime.key(key) { androidx.compose.foundation.lazy.grid.rememberLazyGridState() }
        RememberPosition(
            key = key,
            ready = !state.loading && state.entries.isNotEmpty(),
            memory = memory,
            restore = { spot -> gridState.scrollToItem(spot.index.coerceIn(0, state.entries.lastIndex), spot.offset) },
            current = { ScrollSpot(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) },
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(padding),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.entries, key = { it.path }, contentType = { if (it.isDirectory) 0 else 1 }) { entry ->
                var menu by remember { mutableStateOf(false) }
                Box {
                    Column(
                        Modifier.combinedClickable(onClick = { onOpen(entry) }, onLongClick = { menu = true }),
                    ) {
                        FormatTile(
                            file = File(entry.path),
                            extension = entry.extension,
                            family = entry.family,
                            isDirectory = entry.isDirectory,
                            size = cell,
                            badge = state.badges[entry.path] ?: TileBadge.NONE,
                        )
                        /** Two lines reserved, but free to grow with the font scale instead of clipping. */
                        Text(
                            entry.name,
                            style = MaterialTheme.typography.bodySmall,
                            minLines = 2,
                            maxLines = 2,
                            /** MiddleEllipsis only works on one line; on two it clips without a mark. */
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    EntryMenu(menu, entry, onDismiss = { menu = false }, onUnpack = onUnpack, context = context)
                }
            }
        }
    }
}

@Composable
private fun EntryMenu(
    expanded: Boolean,
    entry: Entry,
    onDismiss: () -> Unit,
    onUnpack: (File) -> Unit,
    context: android.content.Context,
) {
    val context2 = LocalContext.current
    val addWallpaperFolder = LocalWallpaperFolderAction.current
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (entry.isDirectory) {
            DropdownMenuItem(text = { Text("壁紙のフォルダに追加") }, onClick = {
                onDismiss()
                addWallpaperFolder(entry.path)
                android.widget.Toast.makeText(context2, "壁紙メニューのフォルダに追加しました", android.widget.Toast.LENGTH_SHORT).show()
            })
            return@DropdownMenu
        }
        if (entry.family == FormatFamily.ARCHIVE) {
            DropdownMenuItem(text = { Text("解凍する") }, onClick = {
                onDismiss()
                onUnpack(File(entry.path))
            })
        }
        DropdownMenuItem(text = { Text("ほかのアプリで開く") }, onClick = {
            onDismiss()
            openExternally(context, File(entry.path), chooser = true)
        })
        DropdownMenuItem(text = { Text("共有") }, onClick = {
            onDismiss()
            shareFile(context, File(entry.path))
        })
    }
}

/** Folder long-press: adds the folder to the wallpaper menu. Provided by [BrowseScreen]. */
private val LocalWallpaperFolderAction = androidx.compose.runtime.staticCompositionLocalOf<(String) -> Unit> { {} }
