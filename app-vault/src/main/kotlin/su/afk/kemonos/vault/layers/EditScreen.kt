package su.afk.kemonos.vault.layers

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.extensionOf
import su.afk.kemonos.vault.ui.EmptyNote
import su.afk.kemonos.vault.ui.FormatTile
import su.afk.kemonos.vault.ui.formatDate
import su.afk.kemonos.vault.ui.formatSize
import su.afk.kemonos.ui.scroll.rememberRememberedListState
import java.io.File
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign

/** The Edit menu: PSD and CLIP files folder by folder, or the layer switcher for one of them. */
@Composable
fun EditScreen(state: EditState, vm: EditViewModel, onGrantAccess: () -> Unit) {
    val editor = state.editor
    if (editor != null) {
        BackHandler { vm.close() }
        LayerEditor(editor, vm)
        return
    }
    BackHandler(enabled = state.path.isNotEmpty() && state.query.isBlank()) { vm.up() }
    var searching by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.padding(end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Breadcrumb(
                        rootName = state.rootName.ifEmpty { "編集" },
                        path = if (state.query.isBlank()) state.path else emptyList(),
                        onGo = vm::goTo,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        searching = !searching
                        if (!searching) vm.setQuery("")
                    }) {
                        Icon(if (searching) Icons.Default.Close else Icons.Default.Search, contentDescription = "名前で絞り込む")
                    }
                }
                Text(
                    "PSD・CLIP のレイヤーの表示を切り替えます",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, bottom = 6.dp),
                )
                if (searching) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = vm::setQuery,
                        placeholder = { Text("ファイル名かフォルダ名の一部") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                if (state.query.isBlank()) {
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
                    )
                }
            }
        }
        when {
            !state.hasAccess -> EmptyNote(title = "保管庫を読み込んでいます", body = "Google ドライブの保管庫を開くと、その中の PSD・CLIP がここに並びます。")
            state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.folders.isEmpty() && state.files.isEmpty() -> EmptyNote(
                title = if (state.items.isEmpty()) "PSD・CLIP ファイルはありません" else "見つかりません",
                body = if (state.items.isEmpty()) "保管庫の中の .psd・.psb・.clip がここに並びます。" else "別の言葉で絞り込むか、この階層の絞り込みを外してください。",
            )
            else -> {
                /** Each folder (and the search) keeps its own place. */
                val key = if (state.query.isBlank()) "edit|${state.rootPath}|${state.path.joinToString("/")}" else "edit-search|${state.rootPath}"
                val listState = rememberRememberedListState(key, state.folders.size + state.files.size)
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(state.folders, key = { "d:" + it.path.joinToString("/") }) { folder ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.openFolder(folder) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FormatTile(null, "", null, isDirectory = true, size = 56.dp)
                            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                                Text(folder.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "PSD・CLIP ${folder.files} 件 · ${formatDate(folder.modified)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (folder.preview.isNotEmpty()) {
                            FolderStrip(
                                folder = folder,
                                memoryKey = "edit-strip|${state.rootPath}|${folder.path.joinToString("/")}",
                                onOpen = { item -> vm.open(File(item.path)) },
                                onMore = { vm.openFolder(folder) },
                            )
                        }
                        HorizontalDivider(Modifier.padding(start = 86.dp))
                    }
                    items(state.files, key = { it.path }) { item ->
                        FileRow(item, showFolder = state.query.isNotBlank(), onOpen = { vm.open(File(item.path)) })
                        HorizontalDivider(Modifier.padding(start = 86.dp))
                    }
                }
            }
        }
    }
}

/**
 * The PSD and CLIP files in a folder (and below it), under its row as in
 * Browse: tap one to open it straight away, or the last tile for the folder.
 * Keeps its own scroll place.
 */
@Composable
private fun FolderStrip(folder: LayerFolderEntry, memoryKey: String, onOpen: (LayeredItem) -> Unit, onMore: () -> Unit) {
    val rowState = rememberRememberedListState(memoryKey, folder.preview.size + if (folder.more > 0) 1 else 0)
    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(folder.preview, key = { it.path }, contentType = { 0 }) { item ->
            FormatTile(
                file = File(item.path),
                extension = extensionOf(item.name),
                family = FormatFamily.ART_SOURCE,
                isDirectory = false,
                size = STRIP_TILE,
                modifier = Modifier
                    .clickable(onClickLabel = "開く") { onOpen(item) }
                    .semantics { contentDescription = item.name },
            )
        }
        if (folder.more > 0) {
            item(key = "more", contentType = 1) {
                Box(
                    Modifier
                        .size(STRIP_TILE)
                        .clip(RoundedCornerShape(STRIP_TILE / 6))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(onClickLabel = "フォルダを開く", onClick = onMore),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "ほか\n${folder.more} 件",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** As big as Browse's strip tiles. */
private val STRIP_TILE = 88.dp

/** The folder path is the title: tap a part to go back up to it. */
@Composable
private fun Breadcrumb(rootName: String, path: List<String>, onGo: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(path) { scroll.animateScrollTo(scroll.maxValue) }
    Row(modifier.horizontalScroll(scroll).padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val parts = listOf(rootName) + path
        parts.forEachIndexed { index, name ->
            val last = index == parts.lastIndex
            if (index > 0) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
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

/** A PSD or CLIP file: its saved picture, name, where it is, size and date. */
@Composable
private fun FileRow(item: LayeredItem, showFolder: Boolean, onOpen: () -> Unit) {
    val context = LocalContext.current
    /** Vault files: the picture kept in the encrypted head. Others: read from the file. */
    val thumb by produceState<ImageBitmap?>(null, item.path, item.modified) {
        value = if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(item.path)) {
            val parts = su.afk.kemonos.vault.ui.vaultParts(context)
            parts.root().nodeOf(item.path)?.let { node -> parts.cache().thumbnail(node.id) }
                ?.let { bytes -> android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
        } else {
            LayerThumbs.load(context, File(item.path))?.asImageBitmap()
        }
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
            val image = thumb
            if (image != null) {
                Checkerboard(Modifier.matchParentSize(), cell = 6.dp)
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                FormatTile(null, extensionOf(item.name), FormatFamily.ART_SOURCE, isDirectory = false, size = 56.dp)
            }
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(item.folder.takeIf { showFolder }, extensionOf(item.name).uppercase(), formatSize(item.size), formatDate(item.modified))
                    .filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Checkerboard(modifier: Modifier, cell: Dp = 12.dp) {
    val light = Color(0xFFEDEDED)
    val dark = Color(0xFFD6D6D6)
    Canvas(modifier.clipToBounds()) {
        val c = cell.toPx()
        var y = 0f
        var row = 0
        while (y < size.height) {
            var x = 0f
            var col = 0
            while (x < size.width) {
                drawRect(if ((row + col) % 2 == 0) light else dark, Offset(x, y), Size(c, c))
                x += c
                col++
            }
            y += c
            row++
        }
    }
}

// ---- the layer switcher -------------------------------------------------------------------------

@Composable
private fun LayerEditor(state: EditorState, vm: EditViewModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("layer_editor", android.content.Context.MODE_PRIVATE) }
    /** How much of the screen the picture takes; dragged on the bar between, remembered upright and sideways apart. */
    var splitTall by remember { mutableFloatStateOf(prefs.getFloat("split", 0.55f)) }
    var splitWide by remember { mutableFloatStateOf(prefs.getFloat("split_wide", 0.55f)) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
        EditorBar(state, vm)
        state.saving?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        listOfNotNull(state.message, state.error, state.limitation).forEach { line ->
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = if (line == state.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
            )
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth > maxHeight
            val total = if (wide) maxWidth else maxHeight
            val density = LocalDensity.current
            val split = if (wide) splitWide else splitTall
            val handle = Modifier.pointerInput(wide) {
                detectDragGestures(onDragEnd = {
                    prefs.edit().putFloat(if (wide) "split_wide" else "split", if (wide) splitWide else splitTall).apply()
                }) { change, drag ->
                    change.consume()
                    val moved = with(density) { (if (wide) drag.x else drag.y).toDp() }
                    if (wide) splitWide = (splitWide + moved / total).coerceIn(0.2f, 0.85f)
                    else splitTall = (splitTall + moved / total).coerceIn(0.2f, 0.85f)
                }
            }
            if (wide) {
                /** Sideways: picture left, layers right. */
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(split).fillMaxHeight()) { Preview(state) }
                    SplitHandle(vertical = true, modifier = handle)
                    Box(Modifier.weight(1f - split).fillMaxHeight()) { LayerList(state, vm) }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(split).fillMaxWidth()) { Preview(state) }
                    SplitHandle(vertical = false, modifier = handle)
                    Box(Modifier.weight(1f - split).fillMaxWidth()) { LayerList(state, vm) }
                }
            }
        }
    }
}

@Composable
private fun EditorBar(state: EditorState, vm: EditViewModel) {
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.statusBarsPadding().padding(end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = vm::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "一覧に戻る") }
            Column(Modifier.weight(1f)) {
                Text(state.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.width > 0) {
                    Text(
                        "${state.width} × ${state.height} · 表示 ${state.shownLayers} / ${state.totalLayers} 枚",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = vm::undo, enabled = state.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "元に戻す") }
            IconButton(onClick = vm::redo, enabled = state.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "やり直す") }
            IconButton(onClick = vm::save, enabled = state.preview != null && state.saving == null && state.limitation == null) {
                Icon(Icons.Default.Save, contentDescription = "この表示を PNG で保存")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "そのほかの操作") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("すべて表示") }, onClick = { menu = false; vm.showAll() })
                    DropdownMenuItem(text = { Text("保存されたときの表示に戻す") }, enabled = state.changed, onClick = { menu = false; vm.reset() })
                }
            }
        }
    }
}

/** The bar between the picture and the layers: drag to give one more room. */
@Composable
private fun SplitHandle(vertical: Boolean, modifier: Modifier) {
    Box(
        modifier.then(if (vertical) Modifier.width(18.dp).fillMaxHeight() else Modifier.height(18.dp).fillMaxWidth())
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .then(if (vertical) Modifier.width(4.dp).height(36.dp) else Modifier.height(4.dp).width(36.dp))
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outline),
        )
    }
}

/** The picture, on a checkerboard so clear parts show as clear. Pinch to zoom, double tap to zoom in or out. */
@Composable
private fun Preview(state: EditorState) {
    var zoom by remember(state.path) { mutableFloatStateOf(1f) }
    var pan by remember(state.path) { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(state.path) {
                detectTransformGestures { _, move, scale, _ ->
                    zoom = (zoom * scale).coerceIn(1f, 8f)
                    pan = if (zoom == 1f) Offset.Zero else pan + move
                }
            }
            .pointerInput(state.path) {
                detectTapGestures(onDoubleTap = { at ->
                    /** Double tap: closer where tapped, or back to the whole picture. */
                    if (zoom > 1f) {
                        zoom = 1f
                        pan = Offset.Zero
                    } else {
                        zoom = 2.5f
                        pan = Offset((size.width / 2f - at.x) * 2.5f, (size.height / 2f - at.y) * 2.5f)
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        val image = state.preview
        if (image != null) {
            /** The picture's own shape fitted into the space: the checkerboard covers the picture only. */
            val ratio = image.width.toFloat() / image.height
            val fitsWidth = maxWidth / maxHeight < ratio
            val w = if (fitsWidth) maxWidth else maxHeight * ratio
            val h = if (fitsWidth) maxWidth / ratio else maxHeight
            Box(Modifier.size(w, h).graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y)) {
                Checkerboard(Modifier.matchParentSize())
                Image(
                    bitmap = image,
                    contentDescription = state.name,
                    contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (state.painting || (state.loading && state.error == null)) {
            CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(12.dp).size(28.dp))
        }
    }
}

@Composable
private fun LayerList(state: EditorState, vm: EditViewModel) {
    if (state.loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    /** Each file's layer list keeps its place. */
    val listState = rememberRememberedListState("layers|${state.path}", state.rows.size)
    Column(Modifier.fillMaxSize()) {
        Text(
            "タップで表示・非表示　長押しで「これだけ表示」など",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 2.dp),
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            items(state.rows, key = { it.id }) { row -> LayerLine(row, state.thumbs[row.id], vm) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LayerLine(row: LayerRow, thumb: ImageBitmap?, vm: EditViewModel) {
    val faded = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(enabled = row.drawable, onClick = { vm.toggle(row.id) }, onLongClick = { menu = true })
                .padding(start = (4 + row.depth * 18).dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.toggle(row.id) }, enabled = row.drawable) {
                Icon(
                    if (row.on) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    contentDescription = if (row.on) "表示中(押すと隠す)" else "非表示(押すと表示)",
                    tint = if (row.on) MaterialTheme.colorScheme.primary else faded,
                )
            }
            if (row.isGroup) {
                IconButton(onClick = { vm.toggleExpanded(row.id) }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (row.expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = if (row.expanded) "たたむ" else "開く",
                    )
                }
                Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
            } else {
                /** What the layer holds, on a checkerboard: names like "レイヤー 12" say nothing. */
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                    Checkerboard(Modifier.matchParentSize(), cell = 5.dp)
                    thumb?.let {
                        Image(
                            it,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().graphicsLayer(alpha = if (row.shown) 1f else 0.45f),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    row.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (row.shown) MaterialTheme.colorScheme.onSurface else faded,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.note.isNotEmpty()) {
                    Text(row.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("このレイヤーだけ表示") }, onClick = { menu = false; vm.solo(row.id) })
            if (row.isGroup) {
                DropdownMenuItem(text = { Text("この中をすべて表示") }, onClick = { menu = false; vm.setAllIn(row.id, true) })
                DropdownMenuItem(text = { Text("この中をすべて隠す") }, onClick = { menu = false; vm.setAllIn(row.id, false) })
            }
        }
    }
}
