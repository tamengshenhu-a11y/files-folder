package su.afk.kemonos.vault.browse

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
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import su.afk.kemonos.vault.files.ViewMode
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Key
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
import androidx.compose.material3.Button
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material3.AssistChip
import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.VaultPaths
import kotlinx.coroutines.flow.debounce
import su.afk.kemonos.ui.scroll.ScrollMemory
import su.afk.kemonos.ui.scroll.ScrollSpot
import su.afk.kemonos.ui.scroll.RememberPosition
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.ui.EmptyNote
import su.afk.kemonos.vault.ui.FormatTile
import su.afk.kemonos.vault.ui.Numeric
import su.afk.kemonos.vault.ui.TileBadge
import su.afk.kemonos.vault.ui.formatDate
import su.afk.kemonos.vault.ui.formatSize
import su.afk.kemonos.vault.ui.openExternally
import su.afk.kemonos.vault.ui.shareFile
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
    /** The vault's account, passphrase and upload state. */
    onVault: () -> Unit = {},
) {
    val context = LocalContext.current
    var searching by rememberSaveable { mutableStateOf(state.filter.query.isNotEmpty()) }

    BackHandler(enabled = state.viewer == null && state.postViewer == null && state.path.isNotEmpty()) { vm.up() }

    androidx.compose.runtime.CompositionLocalProvider(
        LocalWallpaperFolderAction provides onAddWallpaperFolder,
        LocalTrashAction provides vm::trash,
    ) {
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
                    VaultHeaderInfo(state)
                    IconButton(onClick = onVault) {
                        Icon(Icons.Default.Key, contentDescription = "保管庫の設定")
                    }
                    IconButton(onClick = vm::refreshFromDrive, enabled = !state.sync.running) {
                        Icon(Icons.Default.Refresh, contentDescription = "Google ドライブから読み直す")
                    }
                    if (state.level == Level.FILES) {
                        ColumnsMenu(columns = state.postColumns, onChoose = vm::setPostColumns)
                    } else {
                        ViewMenu(
                            grid = state.grid,
                            below = state.gridBelow,
                            onChoose = vm::setView,
                            previewReversed = state.previewReversed,
                            onPreviewReversed = vm::setPreviewReversed,
                        )
                    }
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
                su.afk.kemonos.vault.ui.LevelBar(
                    level = state.level,
                    all = state.levels,
                    levels = state.presentLevels,
                    extensions = state.extensions,
                    onPick = vm::setSort,
                    onToggleExtension = vm::toggleExtension,
                    onClearFilter = vm::clearFilter,
                    onApplyBelow = vm::applyBelow,
                    onReset = vm::resetLevel,
                    trailing = if (state.zipViewApplies) {
                        { ZipViewChip(view = state.zipView, onChoose = vm::setZipView) }
                    } else null,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        VaultBanners(state)
        state.notice?.let { notice -> NoticeBar(notice, state.noticeFolder, onDismiss = vm::dismissNotice) }
        if (state.level == Level.FILES && state.zipView == ZipView.BUTTONS && state.hereZips.isNotEmpty()) {
            val here = VaultPaths.pathOf(state.path)
            ZipSwitch(
                zips = state.hereZips,
                shown = (state.hereScope as? PostScope.Zip)?.path,
                onShow = { zip -> vm.showZip(here, zip) },
            )
        }

        Box(Modifier.weight(1f)) {
            when {
                !state.open -> EmptyNote(
                    title = "保管庫を読み込んでいます",
                    body = "Google ドライブの保管庫の一覧を読み、名前を端末で復号しています。",
                )
                !state.loading && state.totalInFolder == 0 && state.path.isEmpty() -> EmptyNote(
                    title = "保管庫はまだ空です",
                    body = "ダウンロードメニューで保存したファイルは、暗号化されて Google ドライブの「${state.rootName}」に入り、ここに表示されます。" +
                        "端末に保存済みのファイルも、フォルダを選んで取り込めます。",
                    action = { Button(onClick = onVault) { Text("端末のファイルを取り込む") } },
                )
                !state.loading && state.entries.isEmpty() -> EmptyNote(
                    title = if (state.filter.isActive) "条件に合うものがありません" else "このフォルダは空です",
                    body = if (state.filter.isActive) "「${state.level.label}」階層の形式や名前の絞り込みを外すと、${state.totalInFolder} 件すべてが表示されます。"
                    else "上の階層に戻るには、戻る操作か左上のフォルダ名を使います。",
                )
                /** Inside a post: its files as tiles, 2–4 to a row by pinching; a file opens full size. */
                state.level == Level.FILES -> {
                    val here = VaultPaths.pathOf(state.path)
                    PostGrid(
                        entries = state.entries,
                        columns = state.postColumns,
                        onColumns = vm::setPostColumns,
                        badges = state.badges,
                        /** The same place as this folder's tiles before: a kept position still applies. */
                        memoryKey = ScrollMemory.folderKey(state.rootPath, state.path, grid = true) + PostZips.memoryTag(state.hereScope),
                        ready = !state.loading && state.entries.isNotEmpty(),
                        memory = vm.scrollMemory,
                        focus = state.postFocus?.takeIf { it.fromGrid && it.folderPath == here }?.file,
                        onFocusShown = vm::postFocusShown,
                        onOpen = { entry -> if (entry.isDirectory) vm.open(entry) else vm.openPostViewer(here, entry, fromGrid = true) },
                        menu = { entry, expanded, onDismiss -> EntryMenu(expanded, entry, onDismiss, onUnpack, context) },
                    )
                }
                state.grid -> Grid(
                    state,
                    onOpen = { entry -> openEntry(entry, vm, onUnpack, onEditLayers, context) },
                    onUnpack,
                    context,
                    vm.scrollMemory,
                    onZip = vm::openZip,
                )
                else -> ListBody(
                    state = state,
                    onOpen = { entry -> openEntry(entry, vm, onUnpack, onEditLayers, context) },
                    /** A file under a folder's row: every file of that folder, one full size at a time. */
                    onPreview = { folder, file -> vm.openPostViewer(folder.path, file, fromGrid = false) },
                    onUnpack = onUnpack,
                    context = context,
                    memory = vm.scrollMemory,
                    onFocusShown = vm::postFocusShown,
                    onZip = { post, zip -> vm.toggleZip(post.path, zip.path) },
                )
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }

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

    state.postViewer?.let { viewer ->
        PostViewer(
            viewer = viewer,
            levels = state.levels,
            presentLevels = state.presentLevels,
            badges = state.badges,
            onCurrent = vm::postViewerAt,
            onClose = vm::closePostViewer,
            onPick = vm::setViewerSort,
            onToggleExtension = vm::toggleViewerExtension,
            onClearFilter = vm::clearViewerFilter,
            onApplyBelow = vm::applyViewerBelow,
            onReset = vm::resetViewerLevel,
            onAction = { entry ->
                when {
                    /** These go to another menu: the viewer closes, so coming back shows the posts. */
                    entry.family == FormatFamily.ARCHIVE -> {
                        vm.closePostViewer()
                        onUnpack(File(entry.path))
                    }
                    su.afk.kemonos.vault.layers.LayerFiles.isLayeredName(entry.name) -> {
                        vm.closePostViewer()
                        onEditLayers(File(entry.path))
                    }
                    else -> openExternally(context, File(entry.path))
                }
            },
            onShare = { entry -> shareFile(context, File(entry.path)) },
            onOpenExternally = { entry -> openExternally(context, File(entry.path), chooser = true) },
        )
    }
}

/** Tiles to a row inside a post, for those who do not pinch; pinching sets the same. */
@Composable
private fun ColumnsMenu(columns: Int, onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.GridView, contentDescription = "1列の数（今は $columns つ）")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                "1列の数（ピンチでも変えられます）",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            (PostColumns.MIN..PostColumns.MAX).forEach { n ->
                DropdownMenuItem(
                    text = { Text("$n つ", fontWeight = if (n == columns) FontWeight.SemiBold else FontWeight.Normal) },
                    trailingIcon = { if (n == columns) Icon(Icons.Default.Check, contentDescription = "選択中") },
                    onClick = {
                        onChoose(n)
                        open = false
                    },
                )
            }
        }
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
        su.afk.kemonos.vault.layers.LayerFiles.isLayeredName(entry.name) -> onEditLayers(File(entry.path))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListBody(
    state: BrowseState,
    onOpen: (Entry) -> Unit,
    onPreview: (folder: Entry, file: Entry) -> Unit,
    onUnpack: (File) -> Unit,
    context: android.content.Context,
    memory: ScrollMemory? = null,
    onFocusShown: () -> Unit = {},
    /** A zip's button beside a post's name ([ZipView.BUTTONS]). */
    onZip: (post: Entry, zip: PostZip) -> Unit = { _, _ -> },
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
                        val zips = state.postZips[entry.path].orEmpty()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                entry.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                /** MiddleEllipsis only works on one line; on two it clips without a mark. */
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            /** Beside the post's name, one per zip: the strip under the row switches to it. */
                            if (zips.isNotEmpty()) {
                                ZipButtons(
                                    zips = zips,
                                    shown = state.zipShown[entry.path],
                                    onPress = { zip -> onZip(entry, zip) },
                                    /** Measured first, so the name has the rest; several scroll within this. */
                                    modifier = Modifier.padding(start = 8.dp).widthIn(max = ZIP_BUTTONS_MAX),
                                )
                            }
                        }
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
                    memoryKey = ScrollMemory.stripKey(entry.path) + preview.tag + if (preview.reversed) "|r" else "",
                    memory = memory,
                    focus = state.postFocus?.takeIf { !it.fromGrid && it.folderPath == entry.path }?.file,
                    onFocusShown = onFocusShown,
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
    /** A file to bring into view: the one the post viewer ended on. */
    focus: String? = null,
    onFocusShown: () -> Unit = {},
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
    androidx.compose.runtime.LaunchedEffect(focus) {
        val target = focus ?: return@LaunchedEffect
        val index = preview.files.indexOfFirst { it.path == target }
        if (index >= 0) {
            val info = rowState.layoutInfo
            val whole = info.visibleItemsInfo.any { it.index == index && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset }
            if (!whole) rowState.scrollToItem((index - 1).coerceAtLeast(0))
        }
        onFocusShown()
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

/** Room for the zip buttons beside a post's name: about three, the rest by scrolling. */
private val ZIP_BUTTONS_MAX = 168.dp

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
    /** A zip's button under a post's name ([ZipView.BUTTONS]): opens the post showing that zip. */
    onZip: (post: Entry, zipPath: String) -> Unit = { _, _ -> },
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
                        state.postZips[entry.path]?.let { zips ->
                            ZipButtons(
                                zips = zips,
                                shown = state.zipShown[entry.path],
                                onPress = { zip -> onZip(entry, zip.path) },
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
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
    val trash = LocalTrashAction.current
    var confirm by remember { mutableStateOf(false) }
    /** A small file sent in a pack is only marked deleted in it: there is nothing to put in Drive's trash. */
    val packed = remember(entry.path, expanded, confirm) {
        (expanded || confirm) && !entry.isDirectory &&
            su.afk.kemonos.vault.ui.vaultParts(context2).root().nodeOf(entry.path)?.id?.let(su.afk.kemonos.vault.crypto.VaultPack::splitId) != null
    }
    if (confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (packed) "削除" else "ゴミ箱へ移す") },
            text = {
                Text(
                    if (packed) "「${entry.name}」を削除します。まとめて送った小さいファイルの 1 つのため、ドライブのゴミ箱には入らず、元に戻せません。"
                    else "「${entry.name}」${if (entry.isDirectory) "（中身ごと）" else ""}を Google ドライブのゴミ箱へ移します。30 日以内ならドライブから戻せます。",
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; trash(entry) }) { Text(if (packed) "削除" else "移す") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("キャンセル") } },
        )
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (entry.isDirectory) {
            DropdownMenuItem(text = { Text("壁紙のフォルダに追加") }, onClick = {
                onDismiss()
                addWallpaperFolder(entry.path)
                android.widget.Toast.makeText(context2, "壁紙メニューのフォルダに追加しました", android.widget.Toast.LENGTH_SHORT).show()
            })
            DropdownMenuItem(text = { Text("ゴミ箱へ移す") }, onClick = {
                onDismiss()
                confirm = true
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
        DropdownMenuItem(text = { Text(if (packed) "削除" else "ゴミ箱へ移す") }, onClick = {
            onDismiss()
            confirm = true
        })
    }
}

/** Long-press "move to trash", provided by [BrowseScreen]. */
private val LocalTrashAction = androidx.compose.runtime.staticCompositionLocalOf<(Entry) -> Unit> { {} }

/** Size of the vault and what waits to go up, right of the path. */
@Composable
private fun VaultHeaderInfo(state: BrowseState) {
    Column(
        horizontalAlignment = Alignment.End,
        modifier = Modifier.padding(start = 4.dp, end = 2.dp).semantics(mergeDescendants = true) {},
    ) {
        if (state.vaultBytes >= 0) {
            Text(
                "保管庫 ${formatSize(state.vaultBytes)}",
                style = MaterialTheme.typography.labelMedium.merge(Numeric),
                maxLines = 1,
            )
            Text(
                "${state.vaultFiles} 件・暗号化済み",
                style = MaterialTheme.typography.labelSmall.merge(Numeric),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (state.upload.waitingFiles > 0) {
            Text(
                "送信待ち ${state.upload.waitingFiles} 件",
                style = MaterialTheme.typography.labelSmall.merge(Numeric),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
    }
}

/** Reading the vault from Drive, and uploads in progress or stopped. */
@Composable
private fun VaultBanners(state: BrowseState) {
    if (state.sync.running) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(
                "Google ドライブから保管庫を読んでいます… ${state.sync.read} 件",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    } else if (state.sync.error != null) {
        Surface(color = MaterialTheme.colorScheme.errorContainer) {
            Text(
                "保管庫を読み直せませんでした: ${state.sync.error}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
    val upload = state.upload
    if (upload.current != null && upload.total > 0) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    (if (upload.active > 1) "暗号化して ${upload.active} 件を同時にアップロード中" else "暗号化してアップロード中: ${upload.current.substringAfterLast('/')}") +
                        (if (upload.speed > 0) "（${su.afk.kemonos.vault.ui.formatSize(upload.speed)}/秒）" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { (upload.sent.toFloat() / upload.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
    } else if (upload.problem != null && upload.waitingFiles > 0) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(
                upload.problem,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

/** Folder long-press: adds the folder to the wallpaper menu. Provided by [BrowseScreen]. */
private val LocalWallpaperFolderAction = androidx.compose.runtime.staticCompositionLocalOf<(String) -> Unit> { {} }

/**
 * A result shown above the list until closed. With [driveFolder] (a folder
 * Drive kept) it also opens that folder in Google Drive, where what this app
 * cannot see or move can be deleted.
 */
@Composable
internal fun NoticeBar(notice: String, driveFolder: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        if (driveFolder == null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
                TextButton(onClick = onDismiss) { Text("閉じる") }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp)) {
                Text(notice, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        val open = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(TrashNotice.driveUrl(driveFolder)))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(open) }.onFailure {
                            android.widget.Toast.makeText(context, "開けるアプリがありません。", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("ドライブで開く") }
                    TextButton(onClick = onDismiss) { Text("閉じる") }
                }
            }
        }
    }
}

/**
 * How a post's zips show, right of the sort chip (投稿・ファイル階層): expanded
 * into the post, or behind a button each beside the post's name.
 */
@Composable
private fun ZipViewChip(view: ZipView, onChoose: (ZipView) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            label = { Text("zip: ${view.label}") },
            leadingIcon = { Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp)) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.semantics { contentDescription = "zip の扱い（今は「${view.title}」）" },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                "zip の扱い（すべての投稿）",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ZipView.entries.forEach { each ->
                val current = each == view
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text(each.title, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal)
                            Text(
                                each.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingIcon = { if (current) Icon(Icons.Default.Check, contentDescription = "選択中") },
                    onClick = {
                        onChoose(each)
                        open = false
                    },
                    modifier = Modifier.widthIn(max = 320.dp),
                )
            }
        }
    }
}

/**
 * One button per zip of a post, as many as it has: the one shown is filled.
 * Several scroll sideways when they do not fit.
 */
@Composable
private fun ZipButtons(zips: List<PostZip>, shown: String?, onPress: (PostZip) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        zips.forEach { zip ->
            androidx.compose.runtime.key(zip.path) {
                ZipPill(
                    label = zip.label,
                    selected = zip.path == shown,
                    description = "${zip.label}（${zip.name}、${zip.files} ファイル）" +
                        if (zip.path == shown) "を表示中。押すと投稿のファイルに戻ります" else "に切り替える",
                    onClick = { onPress(zip) },
                )
            }
        }
    }
}

/** Inside a post with buttons: its own files or one zip's, for its tiles. */
@Composable
private fun ZipSwitch(zips: List<PostZip>, shown: String?, onShow: (String?) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZipPill(
            label = "投稿",
            selected = shown == null,
            icon = false,
            description = "投稿のファイル" + if (shown == null) "を表示中" else "に切り替える",
            onClick = { onShow(null) },
        )
        zips.forEach { zip ->
            androidx.compose.runtime.key(zip.path) {
                ZipPill(
                    label = "${zip.label}  ${zip.files}",
                    selected = zip.path == shown,
                    description = "${zip.label}（${zip.name}、${zip.files} ファイル）" + if (zip.path == shown) "を表示中" else "に切り替える",
                    onClick = { onShow(zip.path) },
                )
            }
        }
    }
}

/** A small rounded button that fits beside a name: filled while what it shows is on screen. */
@Composable
private fun ZipPill(label: String, selected: Boolean, description: String, onClick: () -> Unit, icon: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .heightIn(min = 30.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) colors.primary else colors.secondaryContainer)
            .clickable(onClick = onClick, role = Role.Button)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                this.selected = selected
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = if (selected) colors.onPrimary else colors.onSecondaryContainer
        if (icon) Icon(Icons.Default.FolderZip, contentDescription = null, tint = content, modifier = Modifier.size(14.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium.merge(Numeric),
            color = content,
            maxLines = 1,
            modifier = Modifier.padding(start = if (icon) 4.dp else 0.dp),
        )
    }
}
