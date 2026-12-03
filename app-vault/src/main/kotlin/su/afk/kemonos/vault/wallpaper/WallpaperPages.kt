package su.afk.kemonos.vault.wallpaper

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import su.afk.kemonos.vault.ui.LocalFileImageLoader
import su.afk.kemonos.vault.ui.Numeric
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import su.afk.kemonos.ui.scroll.rememberRememberedListState
import su.afk.kemonos.ui.scroll.rememberRememberedGridState
import su.afk.kemonos.ui.scroll.rememberRememberedScrollState

// ---- top bar shared by the pages -----------------------------------------------------------

@Composable
private fun PageBar(title: String, subtitle: String?, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall.merge(Numeric), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            actions()
        }
    }
}

// ---- album and folder pictures ------------------------------------------------------------

@Composable
fun AlbumPage(id: String, ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    val album = data.albums.firstOrNull { it.id == id } ?: return
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        vm.addPicked(id, uris)
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar(album.name, "${ui.pictures.size} 枚", onBack = { vm.back() }) {
            IconButton(onClick = { renaming = true }) { Icon(Icons.Default.Edit, contentDescription = "名前を変える") }
            TextButton(onClick = { vm.start(WpSource.Album(id)) }) { Text("開始") }
        }
        Box(Modifier.weight(1f)) {
            PictureGrid(
                pictures = ui.pictures,
                data = data,
                source = WpSource.Album(id),
                onStart = { vm.start(WpSource.Album(id), it) },
                onCrop = { vm.open(WpPage.Crop(it)) },
                onRemove = { vm.removeFromAlbum(id, it) },
                empty = "＋ で画像を追加します。保存フォルダ（ダウンロードした作品）からも、ほかのアプリのファイルからも選べます。",
            )
            FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 20.dp)) {
                Icon(Icons.Default.Add, contentDescription = "画像を追加")
            }
        }
    }
    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("画像を追加") },
            text = {
                Column {
                    TextButton(onClick = { adding = false; vm.open(WpPage.PickPictures(id)) }, modifier = Modifier.fillMaxWidth()) {
                        Text("保存フォルダの画像から選ぶ", modifier = Modifier.fillMaxWidth())
                    }
                    TextButton(onClick = { adding = false; pickFiles.launch(arrayOf("image/*", "video/*")) }, modifier = Modifier.fillMaxWidth()) {
                        Text("ほかのアプリ（ファイル）から選ぶ", modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = { TextButton(onClick = { adding = false }) { Text("キャンセル") } },
        )
    }
    if (renaming) {
        NameDialog(title = "アルバムの名前", initial = album.name, confirm = "変える", onDismiss = { renaming = false }) { name ->
            vm.renameAlbum(id, name)
            renaming = false
        }
    }
}

@Composable
fun FolderPage(path: String, ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar(
            File(path).name,
            "${ui.pictures.size} 件   ${shortStoragePath(path)}" + if (data.folders.firstOrNull { it.path == path }?.recursive == true) "(中のフォルダも含む)" else "",
            onBack = { vm.back() },
        ) {
            IconButton(onClick = { vm.refreshStatus() }) { Icon(Icons.Default.Refresh, contentDescription = "読み直す") }
            TextButton(onClick = { vm.start(WpSource.Folder(path)) }) { Text("開始") }
        }
        PictureGrid(
            pictures = ui.pictures,
            data = data,
            source = WpSource.Folder(path),
            onStart = { vm.start(WpSource.Folder(path), it) },
            onCrop = { vm.open(WpPage.Crop(it)) },
            onRemove = null,
            empty = "このフォルダには壁紙にできるファイル（画像・GIF・動画）がありません。",
        )
    }
}

/**
 * Portrait tiles, like the screen they end up on. The flag marks the picture
 * on screen now; the crop mark, pictures with a chosen part.
 */
@Composable
private fun PictureGrid(
    pictures: List<ImageRef>,
    data: WpData,
    source: WpSource,
    onStart: (ImageRef) -> Unit,
    onCrop: (ImageRef) -> Unit,
    onRemove: ((ImageRef) -> Unit)?,
    empty: String,
) {
    if (pictures.isEmpty()) {
        Text(empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = rememberRememberedGridState("wp-pictures|$source", pictures.size),
        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 100.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(pictures, key = { it }) { ref ->
            var menu by remember { mutableStateOf(false) }
            val current = data.active == source && data.current == ref
            Box(Modifier.aspectRatio(9f / 16f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable { menu = true }) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(ref.asModel()).size(360, 640).build(),
                    imageLoader = LocalFileImageLoader.current,
                    contentDescription = File(ref).name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (current) Badge(Icons.Default.Flag, "表示中", Alignment.TopStart) else KindBadge(ref)
                if (data.crops[ref]?.isNotEmpty() == true) Badge(Icons.Default.Crop, "切り抜きあり", Alignment.TopEnd)
                Box(Modifier.align(Alignment.BottomEnd)) {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "操作", tint = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(6.dp)))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("ここから開始") }, onClick = { menu = false; onStart(ref) })
                        /** A video plays as it is: filled or fitted, never cut. */
                        if (WallpaperStore.kindOf(ref) != WpMediaKind.VIDEO) {
                            DropdownMenuItem(text = { Text("切り抜く範囲を決める") }, onClick = { menu = false; onCrop(ref) })
                        }
                        if (onRemove != null) DropdownMenuItem(text = { Text("アルバムから外す") }, onClick = { menu = false; onRemove(ref) })
                    }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Badge(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, at: Alignment) {
    Icon(
        icon,
        contentDescription = label,
        tint = Color.White,
        modifier = Modifier.align(at).padding(6.dp).background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(6.dp)).padding(4.dp).size(18.dp),
    )
}

// ---- crop ----------------------------------------------------------------------------------

/**
 * The part of a picture to show, per size mode. The frame keeps the
 * wallpaper's shape: drag it to move, pinch to make it larger or smaller.
 */
@Composable
fun CropPage(ui: WpUi, vm: WallpaperViewModel) {
    val crop = ui.crop ?: return
    val rect = crop.crops[crop.mode]
    var box by remember { mutableStateOf(IntSize.Zero) }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier.weight(1f).fillMaxWidth().statusBarsPadding().padding(16.dp).onSizeChanged { box = it },
            contentAlignment = Alignment.Center,
        ) {
            if (crop.imageWidth > 0 && rect != null && box.width > 0) {
                /** Where the picture sits inside the box (fitted), in pixels. */
                val scale = minOf(box.width / crop.imageWidth.toFloat(), box.height / crop.imageHeight.toFloat())
                val shownW = crop.imageWidth * scale
                val shownH = crop.imageHeight * scale
                val ox = (box.width - shownW) / 2
                val oy = (box.height - shownH) / 2
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(crop.ref.asFullModel()).size(1440, 2560).build(),
                    imageLoader = LocalFileImageLoader.current,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                Canvas(
                    Modifier.fillMaxSize().pointerInput(crop.mode, shownW, shownH) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            vm.moveCrop(pan.x / shownW, pan.y / shownH, zoom)
                        }
                    },
                ) {
                    val l = ox + rect.left * shownW
                    val t = oy + rect.top * shownH
                    val w = rect.width * shownW
                    val h = rect.height * shownH
                    val shade = Color.Black.copy(alpha = 0.55f)
                    drawRect(shade, Offset(ox, oy), Size(shownW, t - oy))
                    drawRect(shade, Offset(ox, t + h), Size(shownW, oy + shownH - t - h))
                    drawRect(shade, Offset(ox, t), Size(l - ox, h))
                    drawRect(shade, Offset(l + w, t), Size(ox + shownW - l - w, h))
                    drawRect(Color.White, Offset(l, t), Size(w, h), style = Stroke(width = 2.dp.toPx()))
                    for (i in 1..2) {
                        drawLine(Color.White.copy(alpha = 0.8f), Offset(l + w * i / 3, t), Offset(l + w * i / 3, t + h), strokeWidth = 1.dp.toPx())
                        drawLine(Color.White.copy(alpha = 0.8f), Offset(l, t + h * i / 3), Offset(l + w, t + h * i / 3), strokeWidth = 1.dp.toPx())
                    }
                }
            } else if (crop.unreadable) {
                Text(
                    "この画像は読み込めません。移動・削除されたか、壊れている可能性があります。",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Surface(color = Color.Black) {
            Column(Modifier.navigationBarsPadding()) {
                SecondaryTabRow(selectedTabIndex = crop.mode.ordinal, containerColor = Color.Black, contentColor = Color.White) {
                    Tab(selected = crop.mode == WpSize.FIXED, onClick = { vm.setCropMode(WpSize.FIXED) }, text = { Text("画面に合わせる") })
                    Tab(selected = crop.mode == WpSize.SCROLLABLE, onClick = { vm.setCropMode(WpSize.SCROLLABLE) }, text = { Text("横に広く") })
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = vm::cancelCrop) { Icon(Icons.Default.Close, contentDescription = "やめる", tint = Color.White) }
                    val ready = crop.imageWidth > 0 && rect != null
                    IconButton(onClick = vm::resetCrop, enabled = ready) {
                        Icon(Icons.Default.RestartAlt, contentDescription = "中央に戻す", tint = if (ready) Color.White else Color.White.copy(alpha = 0.38f))
                    }
                    IconButton(onClick = vm::saveCrop, enabled = ready) {
                        Icon(Icons.Default.Check, contentDescription = "保存", tint = if (ready) Color.White else Color.White.copy(alpha = 0.38f))
                    }
                }
            }
        }
    }
}

// ---- pickers -------------------------------------------------------------------------------

/** Pictures from the save folder (and below), several at once, into an album. */
@Composable
fun PicturePicker(ui: WpUi, onConfirm: () -> Unit, vm: WallpaperViewModel) {
    val picker = ui.picker ?: return
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar("画像を選ぶ", shortStoragePath(picker.dir).ifEmpty { "ストレージ" }, onBack = { vm.back() }) {
            if (picker.pictures.isNotEmpty()) TextButton(onClick = vm::pickAllHere) { Text("ここをすべて") }
        }
        WpLevelBar(ui, vm, extensions = picker.allPictures)
        Box(Modifier.weight(1f)) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = rememberRememberedGridState("wp-picker|${picker.dir}", 1 + picker.subfolders.size + picker.pictures.size, ready = !picker.loading),
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "up") {
                    FolderRow("上のフォルダへ", enabled = picker.dir != su.afk.kemonos.vault.files.VaultPaths.ROOT.path, onClick = vm::pickerUp)
                }
                items(picker.subfolders, key = { "d:$it" }, span = { GridItemSpan(maxLineSpan) }) { dir ->
                    FolderRow(File(dir).name, onClick = { vm.browsePicker(dir) })
                }
                items(picker.pictures, key = { "p:$it" }) { ref ->
                    val selected = ref in picker.selected
                    Box(Modifier.aspectRatio(9f / 16f).clip(RoundedCornerShape(8.dp)).clickable { vm.togglePicked(ref) }) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current).data(ref.asModel()).size(360, 640).build(),
                            imageLoader = LocalFileImageLoader.current,
                            contentDescription = File(ref).name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (selected) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
                        Icon(
                            if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = if (selected) "選択中" else "未選択",
                            tint = Color.White,
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(50)).size(26.dp),
                        )
                    }
                }
            }
            if (picker.loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${picker.selected.size} 枚を選択", style = MaterialTheme.typography.bodyMedium.merge(Numeric), modifier = Modifier.weight(1f))
                Button(onClick = onConfirm, enabled = picker.selected.isNotEmpty()) { Text("アルバムに追加") }
            }
        }
    }
}

/** A folder for the folder list; starts at the save folder. */
@Composable
fun FolderChooser(ui: WpUi, vm: WallpaperViewModel) {
    val picker = ui.picker ?: return
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar("フォルダを選ぶ", shortStoragePath(picker.dir).ifEmpty { "ストレージ" }, onBack = { vm.back() })
        WpLevelBar(ui, vm, extensions = emptyList())
        LazyColumn(Modifier.weight(1f), state = rememberRememberedListState("wp-folderpick|${picker.dir}", 1 + picker.subfolders.size, ready = !picker.loading), contentPadding = PaddingValues(8.dp)) {
            item(key = "up") {
                FolderRow("上のフォルダへ", enabled = picker.dir != su.afk.kemonos.vault.files.VaultPaths.ROOT.path, onClick = vm::pickerUp)
            }
            items(picker.subfolders, key = { it }) { dir -> FolderRow(File(dir).name, onClick = { vm.browsePicker(dir) }) }
        }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "このフォルダの画像 ${picker.pictures.size} 枚",
                    style = MaterialTheme.typography.bodyMedium.merge(Numeric),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = vm::confirmFolder, enabled = picker.pictures.isNotEmpty()) { Text("このフォルダを追加") }
            }
        }
    }
}

/** Creator folders of the save folder; several can be ticked. */
@Composable
fun CreatorChooser(ui: WpUi, vm: WallpaperViewModel) {
    val creators = ui.creators
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar("作者フォルダを選ぶ", "いくつでも選べます", onBack = { vm.back() }) {
            if (!creators.isNullOrEmpty()) {
                val all = ui.chosenCreators.size == creators.size
                TextButton(onClick = { creators.forEach { if ((it.path in ui.chosenCreators) == all) vm.toggleCreator(it.path) } }) {
                    Text(if (all) "選択を外す" else "すべて")
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                creators == null -> LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                creators.isEmpty() -> Text(
                    "保存フォルダに、壁紙にできるファイル(画像・GIF・動画)のある作者フォルダがありません。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
                else -> LazyColumn(state = rememberRememberedListState("wp-creators", creators.size), contentPadding = PaddingValues(8.dp)) {
                    items(creators, key = { it.path }) { creator ->
                        val chosen = creator.path in ui.chosenCreators
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.toggleCreator(creator.path) }.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (chosen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = if (chosen) "選択中" else "未選択",
                                tint = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            )
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(creator.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${creator.files} 件(投稿のフォルダの中も含む)", style = MaterialTheme.typography.bodySmall.merge(Numeric), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${ui.chosenCreators.size} 人を選択", style = MaterialTheme.typography.bodyMedium.merge(Numeric), modifier = Modifier.weight(1f))
                Button(onClick = vm::confirmCreators, enabled = ui.chosenCreators.isNotEmpty()) { Text("次へ") }
            }
        }
    }
}

/**
 * One creator's files with the post folders taken away: everything in one
 * grid. Choose some for an album named after the creator, or take the whole
 * creator as a folder. Several creators come one after another.
 */
@Composable
fun CreatorFilesPage(page: WpPage.CreatorFiles, ui: WpUi, vm: WallpaperViewModel) {
    val v = ui.virtual ?: return
    val name = File(v.path).name
    val progress = if (page.creators.size > 1) "${page.index + 1} / ${page.creators.size} 人目 · " else ""
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar(name, "$progress${v.files.size} 件(フォルダをまとめて表示)", onBack = { vm.back() }) {
            if (v.files.isNotEmpty()) {
                val all = v.selected.size == v.files.size
                TextButton(onClick = { vm.selectAllVirtual(!all) }) { Text(if (all) "選択を外す" else "すべて") }
            }
        }
        WpLevelBar(ui, vm, extensions = v.files)
        Box(Modifier.weight(1f)) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = rememberRememberedGridState("wp-virtual|${v.path}", v.files.size),
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(v.files, key = { it }) { ref ->
                    val selected = ref in v.selected
                    Box(Modifier.aspectRatio(9f / 16f).clip(RoundedCornerShape(8.dp)).clickable { vm.toggleVirtual(ref) }) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current).data(ref.asModel()).size(360, 640).build(),
                            imageLoader = LocalFileImageLoader.current,
                            contentDescription = File(ref).name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        KindBadge(ref)
                        if (selected) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
                        Icon(
                            if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = if (selected) "選択中" else "未選択",
                            tint = Color.White,
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(50)).size(26.dp),
                        )
                        /** Which post folder it came from: the folders are gone from view. */
                        Text(
                            File(ref).parentFile?.takeIf { it.absolutePath != v.path }?.name.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.4f)).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            if (v.loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("${v.selected.size} 件を選択", style = MaterialTheme.typography.bodyMedium.merge(Numeric))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.finishCreator(page, wholeFolder = true) }, modifier = Modifier.weight(1f)) {
                        Text("作者ごと追加", maxLines = 1)
                    }
                    Button(onClick = { vm.finishCreator(page, wholeFolder = false) }, modifier = Modifier.weight(1f)) {
                        Text(if (v.selected.isEmpty()) "飛ばす" else "アルバムへ追加", maxLines = 1)
                    }
                }
                Text(
                    "「作者ごと追加」: この作者のフォルダを、投稿のフォルダの中まで含めて壁紙のフォルダにします(あとから増えた分も使われます)。" +
                        "「アルバムへ」: 選んだものを、アルバム「$name」に入れます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** A corner mark for GIFs and videos: they move on the wallpaper. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.KindBadge(ref: ImageRef) {
    when (WallpaperStore.kindOf(ref)) {
        WpMediaKind.VIDEO -> Badge(Icons.Default.PlayArrow, "動画", Alignment.TopStart)
        WpMediaKind.ANIMATED -> Badge(Icons.Default.Gif, "GIF", Alignment.TopStart)
        else -> Unit
    }
}

@Composable
private fun FolderRow(name: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Folder, contentDescription = null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---- schedule editor -----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleEditor(initial: WpSchedule, isNew: Boolean, data: WpData, vm: WallpaperViewModel) {
    var schedule by remember(initial.id) { mutableStateOf(initial) }
    val time = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    var sourceMenu by remember { mutableStateOf(false) }
    var datePicking by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val sources = WallpaperStore.allSources(data)

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBar(if (isNew) "時刻を追加" else "時刻を編集", null, onBack = { vm.back() }) {
            if (!isNew) TextButton(onClick = { deleting = true }) { Text("削除") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberRememberedScrollState("wp-time|${initial.id}")).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state = time) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("オン", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = schedule.active, onCheckedChange = { schedule = schedule.copy(active = it) })
            }
            HorizontalDivider()
            Text("すること", style = MaterialTheme.typography.titleSmall)
            Choice("次の壁紙にする", schedule.action == WpAction.Next) { schedule = schedule.copy(action = WpAction.Next) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Choice("アルバム・フォルダを切り替える", schedule.action is WpAction.SwitchTo) {
                        sources.firstOrNull()?.let { schedule = schedule.copy(action = WpAction.SwitchTo(it)) }
                    }
                }
                Box {
                    TextButton(onClick = { sourceMenu = true }, enabled = sources.isNotEmpty()) {
                        Text(
                            (schedule.action as? WpAction.SwitchTo)?.let { WallpaperStore.nameOf(data, it.source) } ?: "選ぶ ▾",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(expanded = sourceMenu, onDismissRequest = { sourceMenu = false }) {
                        sources.forEach { source ->
                            DropdownMenuItem(
                                text = { Text((if (source is WpSource.Album) "アルバム: " else "フォルダ: ") + WallpaperStore.nameOf(data, source)) },
                                onClick = { schedule = schedule.copy(action = WpAction.SwitchTo(source)); sourceMenu = false },
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
            Text("くり返し", style = MaterialTheme.typography.titleSmall)
            Choice("曜日で", schedule.date == null) { schedule = schedule.copy(date = null) }
            if (schedule.date == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ScheduleTimes.DAY_NAMES.forEachIndexed { index, name ->
                        val day = index + 1
                        FilterChip(
                            selected = day in schedule.days,
                            onClick = { schedule = schedule.copy(days = if (day in schedule.days) schedule.days - day else schedule.days + day) },
                            label = { Text(name) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        schedule.until?.let { "終わり: ${LocalDate.ofEpochDay(it)}" } ?: "終わりの日なし",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { datePicking = "until" }) { Text("日付を選ぶ") }
                    if (schedule.until != null) TextButton(onClick = { schedule = schedule.copy(until = null) }) { Text("なし") }
                }
            }
            Choice("日付で", schedule.date != null) {
                schedule = schedule.copy(date = schedule.date ?: LocalDate.now().toEpochDay())
            }
            if (schedule.date != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(LocalDate.ofEpochDay(schedule.date!!).toString(), style = MaterialTheme.typography.bodyLarge.merge(Numeric), modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { datePicking = "date" }) { Text("日付を選ぶ") }
                }
                Check("毎年くり返す", schedule.yearly) { v -> schedule = schedule.copy(yearly = v) }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.back() }, modifier = Modifier.weight(1f)) { Text("キャンセル") }
                Button(
                    onClick = { vm.saveSchedule(schedule.copy(hour = time.hour, minute = time.minute)) },
                    enabled = schedule.date != null || schedule.days.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }

    datePicking?.let { which ->
        val initialMillis = ((if (which == "date") schedule.date else schedule.until) ?: LocalDate.now().toEpochDay()) * 86_400_000L
        val state = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { datePicking = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        val day = java.time.Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()
                        schedule = if (which == "date") schedule.copy(date = day) else schedule.copy(until = day)
                    }
                    datePicking = null
                }) { Text("決定") }
            },
            dismissButton = { TextButton(onClick = { datePicking = null }) { Text("キャンセル") } },
        ) { DatePicker(state = state) }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("この時刻を削除しますか") },
            confirmButton = { TextButton(onClick = { deleting = false; vm.deleteSchedule(schedule.id) }) { Text("削除") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("キャンセル") } },
        )
    }
}


/** The 壁紙 menu's sort and filter for the level on screen, as in every menu. */
@Composable
private fun WpLevelBar(ui: WpUi, vm: WallpaperViewModel, extensions: List<ImageRef>) {
    val levels by vm.levels.settings.collectAsState()
    su.afk.kemonos.vault.ui.LevelBar(
        level = ui.pickerLevel,
        all = levels,
        levels = su.afk.kemonos.vault.files.Level.entries.toList(),
        extensions = extensions.groupingBy { su.afk.kemonos.vault.files.extensionOf(it.substringAfterLast('/')) }.eachCount().toList(),
        onPick = vm::setSort,
        onToggleExtension = vm::toggleExtension,
        onClearFilter = vm::clearFilter,
        onApplyBelow = vm::applyBelow,
        onReset = vm::resetLevel,
    )
}
