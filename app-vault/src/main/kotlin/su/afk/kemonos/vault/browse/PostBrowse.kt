package su.afk.kemonos.vault.browse

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import su.afk.kemonos.ui.scroll.RememberPosition
import su.afk.kemonos.ui.scroll.ScrollMemory
import su.afk.kemonos.ui.scroll.ScrollSpot
import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.ListFilter
import su.afk.kemonos.vault.files.Listing
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.files.SortOrder
import su.afk.kemonos.vault.layers.LayerFiles
import su.afk.kemonos.vault.ui.AppTheme
import su.afk.kemonos.vault.ui.FormatTile
import su.afk.kemonos.vault.ui.LevelBar
import su.afk.kemonos.vault.ui.Numeric
import su.afk.kemonos.vault.ui.TileBadge
import su.afk.kemonos.vault.ui.formatDate
import su.afk.kemonos.vault.ui.formatSize
import java.io.File
import kotlin.math.abs

/**
 * Tiles to a row inside a post: pinch out for fewer and larger ones, pinch in
 * for more. Plain data: testable off-device.
 */
object PostColumns {
    const val MIN = 2
    const val MAX = 4
    const val DEFAULT = 3

    /** How far a pinch has to open (or close) before the count changes. */
    const val STEP = 1.25f

    fun clamp(columns: Int): Int = columns.coerceIn(MIN, MAX)

    /**
     * The count after a pinch that has zoomed by [zoom] since the last change,
     * or null while it has not gone far enough or the end is reached.
     */
    fun after(columns: Int, zoom: Float): Int? = when {
        zoom >= STEP && columns > MIN -> columns - 1
        zoom <= 1f / STEP && columns < MAX -> columns + 1
        else -> null
    }
}

/** A folder's own files as the post viewer pages through them. Plain data: testable off-device. */
internal object PostFiles {
    /**
     * The folder's own files in [setting]'s order and filter. When the file
     * that was tapped ([mustShow]) is left out by the name filter, that one
     * is not applied, so the tapped file can still be shown; then the format
     * filter likewise. A [mustShow] that is no longer in the folder changes nothing.
     *
     * @param arrange sorts and filters: a plain list, or a post with its zips ([PostZips.arrangeIn]).
     */
    fun arrange(
        direct: List<Entry>,
        setting: LevelSetting,
        mustShow: String? = null,
        arrange: (List<Entry>, SortOrder, ListFilter) -> List<Entry> = Listing::arrange,
    ): List<Entry> {
        val files = direct.filter { !it.isDirectory }
        val full = arrange(files, setting.order, setting.filter)
        if (mustShow == null || full.any { it.path == mustShow } || files.none { it.path == mustShow }) return full
        val formats = arrange(files, setting.order, ListFilter(extensions = setting.extensions))
        if (formats.any { it.path == mustShow }) return formats
        return arrange(files, setting.order, ListFilter())
    }

    /**
     * The file to show once the list changed (a new sort or filter): the same
     * one while it is there; otherwise the next one after it that is left,
     * else the one before, so the place in the folder holds. Unchanged when
     * nothing is left: taking the filter off brings it back.
     */
    fun keep(before: List<Entry>, current: String, after: List<Entry>): String {
        if (after.isEmpty() || after.any { it.path == current }) return current
        val left = after.mapTo(HashSet()) { it.path }
        val at = before.indexOfFirst { it.path == current }
        if (at >= 0) {
            before.subList(at + 1, before.size).firstOrNull { it.path in left }?.let { return it.path }
            before.subList(0, at).lastOrNull { it.path in left }?.let { return it.path }
        }
        return after.first().path
    }

    /** Shown as a picture on its page (and fetched ahead); other files get a page with what can be done with them. */
    fun isPicture(entry: Entry): Boolean = entry.family == FormatFamily.IMAGE || entry.family == FormatFamily.GIF

    /** The tile shows a picture of it: the name would cover it. */
    fun hasPicture(entry: Entry): Boolean = !entry.isDirectory &&
        (isPicture(entry) || entry.family == FormatFamily.VIDEO || LayerFiles.isLayeredName(entry.name))

    /** What the main button of a page that is not a picture does. */
    fun actionLabel(entry: Entry): String = when {
        entry.family == FormatFamily.ARCHIVE -> "解凍する"
        LayerFiles.isLayeredName(entry.name) -> "編集で開く"
        entry.family == FormatFamily.VIDEO -> "ほかのアプリで再生"
        else -> "ほかのアプリで開く"
    }
}

/**
 * A post's own files (投稿階層 → a post), [columns] tiles to a row (2–4),
 * scrolled up and down. Pinch out for fewer and larger tiles, pinch in for
 * more. A file opens the post viewer; a folder opens. Long press: [menu].
 *
 * @param focus a file to bring into view: the one last shown in the viewer.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PostGrid(
    entries: List<Entry>,
    columns: Int,
    onColumns: (Int) -> Unit,
    badges: Map<String, TileBadge>,
    memoryKey: String,
    ready: Boolean,
    memory: ScrollMemory?,
    focus: String?,
    onFocusShown: () -> Unit,
    onOpen: (Entry) -> Unit,
    menu: @Composable (entry: Entry, expanded: Boolean, onDismiss: () -> Unit) -> Unit = { _, _, _ -> },
) {
    val gridState = key(memoryKey) { rememberLazyGridState() }
    RememberPosition(
        key = memoryKey,
        ready = ready,
        memory = memory,
        restore = { spot -> gridState.scrollToItem(spot.index.coerceIn(0, (entries.size - 1).coerceAtLeast(0)), spot.offset) },
        current = { ScrollSpot(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) },
    )

    val latestEntries by rememberUpdatedState(entries)
    val latestColumns by rememberUpdatedState(columns)
    val latestOnColumns by rememberUpdatedState(onColumns)
    /** Back from the viewer: the file it ended on comes into view if it is not already. */
    LaunchedEffect(focus, ready) {
        val target = focus ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        val index = latestEntries.indexOfFirst { it.path == target }
        if (index >= 0) {
            val info = gridState.layoutInfo
            val whole = info.visibleItemsInfo.any {
                it.index == index && it.offset.y >= 0 && it.offset.y + it.size.height <= info.viewportEndOffset
            }
            /** One row above it stays in sight, so it does not land against the edge. */
            if (!whole) gridState.scrollToItem((index - latestColumns).coerceAtLeast(0))
        }
        onFocusShown()
    }

    var pinching by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            /**
             * Before the grid sees the fingers (Initial pass): once two are
             * down, every move is taken, so the grid does not scroll and no
             * tile is tapped while the count changes.
             */
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var zoom = 1f
                    var count = latestColumns
                    var pinched = false
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            pinched = true
                            pinching = true
                            zoom *= event.calculateZoom()
                            PostColumns.after(count, zoom)?.let { next ->
                                count = next
                                zoom = 1f
                                latestOnColumns(next)
                            }
                        }
                        if (pinched) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    pinching = false
                }
            },
    ) {
        val padding = 6.dp
        val gap = 4.dp
        val cell = (maxWidth - padding * 2 - gap * (columns - 1)) / columns
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(padding),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            items(entries, key = { it.path }, contentType = { if (it.isDirectory) 0 else if (PostFiles.hasPicture(it)) 1 else 2 }) { entry ->
                var open by remember { mutableStateOf(false) }
                Box {
                    PostTile(
                        entry = entry,
                        size = cell,
                        badge = badges[entry.path] ?: TileBadge.NONE,
                        modifier = Modifier.combinedClickable(
                            onClickLabel = if (entry.isDirectory) "フォルダを開く" else "大きく表示",
                            onLongClickLabel = "メニュー",
                            onLongClick = { open = true },
                            onClick = { onOpen(entry) },
                        ),
                    )
                    menu(entry, open) { open = false }
                }
            }
        }
        AnimatedVisibility(
            visible = pinching,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ) {
                Text(
                    "1列に $columns つ",
                    style = MaterialTheme.typography.labelLarge.merge(Numeric),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * One square of a post. Pictures, videos (with a play mark) and layered files
 * show themselves; anything else shows its format with the name across it,
 * since "zip" alone does not tell two zips apart.
 */
@Composable
private fun PostTile(entry: Entry, size: Dp, badge: TileBadge, modifier: Modifier = Modifier) {
    val corner = 6.dp
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .semantics(mergeDescendants = true) { contentDescription = entry.name },
    ) {
        FormatTile(
            file = File(entry.path),
            extension = entry.extension,
            family = entry.family,
            isDirectory = entry.isDirectory,
            size = size,
            badge = badge,
            corner = corner,
        )
        if (entry.family == FormatFamily.VIDEO) PlayMark(Modifier.align(Alignment.Center), size * 0.3f)
        when {
            entry.isDirectory -> Text(
                entry.name,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp, vertical = 6.dp),
            )
            !PostFiles.hasPicture(entry) -> {
                /** The archive's notch sits in the bottom corner: the name goes on top there. */
                val top = badge != TileBadge.NONE
                Text(
                    entry.name,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(if (top) Alignment.TopStart else Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                if (top) listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                                else listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                            ),
                        )
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun PlayMark(modifier: Modifier, size: Dp) {
    Icon(
        Icons.Default.PlayArrow,
        contentDescription = null,
        tint = Color.White,
        modifier = modifier
            .size(size)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            .padding(size * 0.14f),
    )
}

/**
 * A folder's own files, one full size at a time (投稿階層): swipe sideways
 * through them. Above, "←" back to where it was opened from (top left), the
 * name, and this level's sort and filter; below, every file of the folder in
 * one row — a tap goes there. A tap on the page hides both for a clear view.
 *
 * @param onCurrent the file on screen changed (a swipe or a tap in the row).
 * @param onAction the main button of a page that is not a picture (unpack, edit, open).
 */
@Composable
internal fun PostViewer(
    viewer: PostViewerState,
    levels: LevelSettings,
    presentLevels: List<Level>,
    badges: Map<String, TileBadge>,
    onCurrent: (String) -> Unit,
    onClose: () -> Unit,
    onPick: (SortKey) -> Unit,
    onToggleExtension: (String) -> Unit,
    onClearFilter: () -> Unit,
    onApplyBelow: () -> Unit,
    onReset: () -> Unit,
    onAction: (Entry) -> Unit,
    onShare: (Entry) -> Unit,
    onOpenExternally: (Entry) -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        /** Dark whatever the phone's setting: pictures read best on black. */
        AppTheme(dark = true) {
            BackHandler(onBack = onClose)
            PostViewerBody(
                viewer, levels, presentLevels, badges, onCurrent, onClose, onPick, onToggleExtension,
                onClearFilter, onApplyBelow, onReset, onAction, onShare, onOpenExternally,
            )
        }
    }
}

@Composable
private fun PostViewerBody(
    viewer: PostViewerState,
    levels: LevelSettings,
    presentLevels: List<Level>,
    badges: Map<String, TileBadge>,
    onCurrent: (String) -> Unit,
    onClose: () -> Unit,
    onPick: (SortKey) -> Unit,
    onToggleExtension: (String) -> Unit,
    onClearFilter: () -> Unit,
    onApplyBelow: () -> Unit,
    onReset: () -> Unit,
    onAction: (Entry) -> Unit,
    onShare: (Entry) -> Unit,
    onOpenExternally: (Entry) -> Unit,
) {
    val files = viewer.files
    val paths = remember(files) { files.map(Entry::path) }
    val byPath = remember(files) { files.associateBy(Entry::path) }
    val pager = rememberPagerState(initialPage = viewer.index) { files.size }
    val scope = rememberCoroutineScope()
    var chrome by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    /**
     * A page that leaves the screen goes back to its normal size without
     * saying so: a new page starts unzoomed, or swiping would stay off
     * (after a tap in the strip, or a new sort, while zoomed in).
     */
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { zoomed = false } }
    val latestCurrent by rememberUpdatedState(viewer.current)
    val latestOnCurrent by rememberUpdatedState(onCurrent)

    /**
     * One effect for both ways, so they cannot cross: a new sort or filter
     * first puts the shown file back on screen, and only then are swipes
     * followed again (a page number from the old order would name another file).
     */
    LaunchedEffect(pager, paths) {
        val at = paths.indexOf(latestCurrent)
        if (at >= 0 && pager.currentPage != at) pager.scrollToPage(at)
        snapshotFlow { pager.settledPage }.collect { page ->
            val path = paths.getOrNull(page) ?: return@collect
            if (path != latestCurrent) latestOnCurrent(path)
        }
    }
    PrefetchNeighbours(pager, paths, wanted = { path -> byPath[path]?.let(PostFiles::isPicture) == true })

    val shown = files.getOrNull(pager.currentPage)
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        AnimatedVisibility(visible = chrome, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().background(Color.Black).statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            shown?.name ?: viewer.folderName,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                        Text(
                            if (shown == null) "0 / ${viewer.total}"
                            else "${pager.currentPage + 1} / ${files.size}   ${formatSize(shown.size)}",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodySmall.merge(Numeric),
                            maxLines = 1,
                        )
                    }
                    if (shown != null) {
                        IconButton(onClick = { onShare(shown) }) { Icon(Icons.Default.Share, "共有", tint = Color.White) }
                        IconButton(onClick = { onOpenExternally(shown) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, "ほかのアプリで開く", tint = Color.White)
                        }
                    }
                }
                LevelBar(
                    level = viewer.level,
                    all = levels,
                    levels = presentLevels,
                    extensions = viewer.extensions,
                    onPick = onPick,
                    onToggleExtension = onToggleExtension,
                    onClearFilter = onClearFilter,
                    onApplyBelow = onApplyBelow,
                    onReset = onReset,
                )
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (files.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("条件に合うファイルがありません", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "「${viewer.level.label}」階層の絞り込みを外すと、${viewer.total} 件すべてが表示されます。",
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                    )
                    Button(onClick = onClearFilter) { Text("絞り込みを外す") }
                }
            } else {
                HorizontalPager(
                    state = pager,
                    userScrollEnabled = !zoomed,
                    beyondViewportPageCount = 1,
                    key = { paths[it] },
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val entry = files[page]
                    if (PostFiles.isPicture(entry)) {
                        ZoomableImage(
                            path = entry.path,
                            active = page == pager.currentPage,
                            onZoomChange = { if (page == pager.currentPage) zoomed = it },
                            onTap = { chrome = !chrome },
                        )
                    } else {
                        FilePage(
                            entry = entry,
                            badge = badges[entry.path] ?: TileBadge.NONE,
                            onAction = { onAction(entry) },
                            onTap = { chrome = !chrome },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = chrome && files.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            ViewerStrip(
                files = files,
                current = pager.currentPage,
                badges = badges,
                onPick = { index ->
                    scope.launch {
                        /** Far away: a jump, not a slide through every page between. */
                        if (abs(index - pager.currentPage) > 3) pager.scrollToPage(index) else pager.animateScrollToPage(index)
                    }
                },
            )
        }
    }
}

/**
 * Every file of the folder in one row under the page; the one on screen is
 * framed and the row follows it, so it stays near the middle.
 */
@Composable
private fun ViewerStrip(files: List<Entry>, current: Int, badges: Map<String, TileBadge>, onPick: (Int) -> Unit) {
    val row = rememberLazyListState(initialFirstVisibleItemIndex = (current - 2).coerceAtLeast(0))
    val step = with(LocalDensity.current) { (STRIP_TILE + STRIP_GAP).roundToPx() }
    LaunchedEffect(current, files.size) {
        val width = row.layoutInfo.viewportSize.width
        val perScreen = if (width > 0) (width / step).coerceAtLeast(1) else 5
        row.animateScrollToItem((current - perScreen / 2).coerceIn(0, (files.size - 1).coerceAtLeast(0)))
    }
    val primary = MaterialTheme.colorScheme.primary
    LazyRow(
        state = row,
        modifier = Modifier.fillMaxWidth().background(Color.Black).navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(STRIP_GAP),
    ) {
        itemsIndexed(files, key = { _, entry -> entry.path }, contentType = { _, _ -> 0 }) { index, entry ->
            val selected = index == current
            val shape = RoundedCornerShape(6.dp)
            Box(
                Modifier
                    .size(STRIP_TILE)
                    .graphicsLayer { alpha = if (selected) 1f else 0.6f }
                    .clip(shape)
                    .clickable(onClickLabel = "表示する") { onPick(index) }
                    .semantics {
                        contentDescription = entry.name
                        this.selected = selected
                    },
            ) {
                FormatTile(
                    file = File(entry.path),
                    extension = entry.extension,
                    family = entry.family,
                    isDirectory = false,
                    size = STRIP_TILE,
                    badge = badges[entry.path] ?: TileBadge.NONE,
                    corner = 6.dp,
                )
                if (entry.family == FormatFamily.VIDEO) PlayMark(Modifier.align(Alignment.Center), STRIP_TILE * 0.4f)
                if (selected) Box(Modifier.matchParentSize().border(2.dp, primary, shape))
            }
        }
    }
}

/** A file that is not a picture: its tile large, what it is, and what can be done with it. */
@Composable
private fun FilePage(entry: Entry, badge: TileBadge, onAction: () -> Unit, onTap: () -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(entry.path) { detectTapGestures(onTap = { onTap() }) },
        contentAlignment = Alignment.Center,
    ) {
        val side = minOf(maxWidth, maxHeight) * 0.55f
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Box {
                FormatTile(
                    file = File(entry.path),
                    extension = entry.extension,
                    family = entry.family,
                    isDirectory = false,
                    size = side,
                    badge = badge,
                    corner = 12.dp,
                )
                if (entry.family == FormatFamily.VIDEO) PlayMark(Modifier.align(Alignment.Center), side * 0.25f)
            }
            Text(
                entry.name,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                "${formatSize(entry.size)}   ${formatDate(entry.modified)}",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall.merge(Numeric),
                modifier = Modifier.padding(top = 4.dp),
            )
            FilledTonalButton(onClick = onAction, modifier = Modifier.padding(top = 16.dp)) {
                Text(PostFiles.actionLabel(entry))
            }
        }
    }
}

private val STRIP_TILE = 60.dp
private val STRIP_GAP = 6.dp
