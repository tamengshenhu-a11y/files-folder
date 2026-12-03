package su.afk.kemonos.vault.wallpaper

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import su.afk.kemonos.vault.ui.EmptyNote
import su.afk.kemonos.vault.ui.LocalFileImageLoader
import su.afk.kemonos.vault.ui.Numeric
import java.io.File
import su.afk.kemonos.ui.scroll.rememberRememberedListState
import su.afk.kemonos.ui.scroll.rememberRememberedScrollState

/** The wallpaper menu: albums and folders to show, when to change, and how it looks. */
@Composable
fun WallpaperScreen(vm: WallpaperViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val data by vm.data.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(Unit) {
        vm.refreshStatus()
        onPauseOrDispose { }
    }
    LaunchedEffect(ui.openChooser) {
        if (ui.openChooser) {
            vm.chooserOpened()
            /**
             * The direct "set this live wallpaper" screen first; some phones only
             * have the general live wallpaper list, so that is the fallback.
             */
            val opened = runCatching { context.startActivity(vm.chooserIntent()) }.isSuccess ||
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.app.WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.isSuccess
            if (!opened) {
                android.widget.Toast.makeText(context, "この端末では壁紙の設定画面を開けませんでした。端末の設定の「壁紙」から「${context.getString(su.afk.kemonos.vault.R.string.wallpaper_label)}」を選んでください。", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    BackHandler(enabled = ui.pages.isNotEmpty()) { vm.back() }

    when (val page = ui.pages.lastOrNull()) {
        is WpPage.Album -> AlbumPage(page.id, ui, data, vm)
        is WpPage.Folder -> FolderPage(page.path, ui, data, vm)
        is WpPage.Crop -> CropPage(ui, vm)
        is WpPage.EditSchedule -> ScheduleEditor(page.schedule, page.isNew, data, vm)
        is WpPage.PickPictures -> PicturePicker(ui, onConfirm = { vm.confirmPicked(page.albumId) }, vm = vm)
        WpPage.ChooseFolder -> FolderChooser(ui, vm)
        WpPage.ChooseCreators -> CreatorChooser(ui, vm)
        is WpPage.CreatorFiles -> CreatorFilesPage(page, ui, vm)
        null -> Tabs(ui, data, vm)
    }
}

@Composable
private fun Tabs(ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("壁紙", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                }
                StatusLine(ui, data, vm)
                SecondaryTabRow(selectedTabIndex = ui.tab.ordinal) {
                    WpTab.entries.forEach { tab ->
                        Tab(selected = ui.tab == tab, onClick = { vm.setTab(tab) }, text = { Text(tab.label) })
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when (ui.tab) {
                WpTab.ALBUMS -> AlbumsTab(ui, data, vm)
                WpTab.FOLDERS -> FoldersTab(ui, data, vm)
                WpTab.SCHEDULE -> ScheduleTab(ui, data, vm)
                WpTab.SETTINGS -> SettingsTab(ui, data, vm)
            }
        }
    }
}

/** What is on screen now, or what is missing for anything to be. */
@Composable
private fun StatusLine(ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                !ui.ourWallpaperActive -> "この壁紙はまだ設定されていません"
                data.active == null -> "表示するアルバムかフォルダを「開始」で選んでください"
                else -> "表示中: ${WallpaperStore.nameOf(data, data.active)}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!ui.ourWallpaperActive) TextButton(onClick = vm::setAsWallpaper) { Text("壁紙に設定") }
    }
}

// ---- albums and folders lists ------------------------------------------------------------

@Composable
private fun AlbumsTab(ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<WpAlbum?>(null) }
    Box(Modifier.fillMaxSize()) {
        if (data.albums.isEmpty()) {
            EmptyNote(
                title = "アルバムがありません",
                body = "＋ でアルバムを作り、画像を追加してから「開始」を押すと、その画像が順に壁紙になります。切り替えの時間は「スケジュール」、見た目は「設定」で決めます。",
            )
        } else {
            LazyColumn(state = rememberRememberedListState("wp-albums", data.albums.size), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(data.albums, key = { it.id }) { album ->
                    val source = WpSource.Album(album.id)
                    SourceCard(
                        title = album.name,
                        subtitle = "${ui.covers[source]?.second ?: album.images.size} 枚",
                        cover = ui.covers[source]?.first,
                        active = data.active == source,
                        onOpen = { vm.open(WpPage.Album(album.id)) },
                        onStart = { vm.start(source) },
                        onDelete = { deleting = album },
                    )
                }
            }
        }
        FloatingActionButton(onClick = { creating = true }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp)) {
            Icon(Icons.Default.Add, contentDescription = "アルバムを作る")
        }
    }
    if (creating) {
        NameDialog(title = "新しいアルバム", initial = "", confirm = "作る", onDismiss = { creating = false }) { name ->
            creating = false
            vm.createAlbum(name)
        }
    }
    deleting?.let { album ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("アルバムを削除しますか") },
            text = { Text("「${album.name}」をアルバムの一覧から消します。画像ファイルはそのままです。") },
            confirmButton = { TextButton(onClick = { vm.deleteAlbum(album.id); deleting = null }) { Text("削除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun FoldersTab(ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    var removing by remember { mutableStateOf<WpFolder?>(null) }
    Box(Modifier.fillMaxSize()) {
        if (data.folders.isEmpty()) {
            EmptyNote(
                title = "フォルダがありません",
                body = "＋ でフォルダを選ぶと、その中の画像・GIF・動画が壁紙になります。中身が増えればそのまま使われます。" +
                    "「作者フォルダから」では作者をいくつでも選び、投稿のフォルダをまとめた一覧から選べます。閲覧メニューでフォルダを長押ししても追加できます。",
            )
        } else {
            LazyColumn(state = rememberRememberedListState("wp-folders", data.folders.size), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(data.folders, key = { it.path }) { folder ->
                    val source = WpSource.Folder(folder.path)
                    SourceCard(
                        title = File(folder.path).name,
                        subtitle = "${ui.covers[source]?.second ?: 0} 件   ${shortStoragePath(folder.path)}" + if (folder.recursive) "(中のフォルダも含む)" else "",
                        cover = ui.covers[source]?.first,
                        active = data.active == source,
                        onOpen = { vm.open(WpPage.Folder(folder.path)) },
                        onStart = { vm.start(source) },
                        onDelete = { removing = folder },
                    )
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.ExtendedFloatingActionButton(
                onClick = { vm.open(WpPage.ChooseCreators) },
                icon = { Icon(Icons.Default.Person, contentDescription = null) },
                text = { Text("作者フォルダから") },
            )
            FloatingActionButton(onClick = { vm.open(WpPage.ChooseFolder) }) {
                Icon(Icons.Default.Add, contentDescription = "フォルダを追加")
            }
        }
    }
    removing?.let { folder ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("一覧から外しますか") },
            text = { Text("「${File(folder.path).name}」を壁紙のフォルダから外します。フォルダと画像はそのままです。") },
            confirmButton = { TextButton(onClick = { vm.removeFolder(folder.path); removing = null }) { Text("外す") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("キャンセル") } },
        )
    }
}

/** "/storage/emulated/0/Pawchiv/hamu" -> "Pawchiv/hamu". */
fun shortStoragePath(path: String): String =
    path.removePrefix(android.os.Environment.getExternalStorageDirectory().absolutePath).trimStart('/')

@Composable
private fun SourceCard(
    title: String,
    subtitle: String,
    cover: ImageRef?,
    active: Boolean,
    onOpen: () -> Unit,
    onStart: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(14.dp),
        border = if (active) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth().height(132.dp),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (cover != null) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(cover.asModel()).size(720, 360).build(),
                    imageLoader = LocalFileImageLoader.current,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            /** Keeps the white text readable on any picture. */
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.6f)))))
            Column(Modifier.align(Alignment.TopStart).padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (active) {
                        Text(
                            "表示中",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.primary).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(subtitle, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall.merge(Numeric), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 2.dp)) {
                TextButton(onClick = onStart) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White)
                    Text("開始", color = Color.White)
                }
                TextButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = null, tint = Color.White)
                    Text("削除", color = Color.White)
                }
            }
        }
    }
}

/** File paths and content addresses both load through Coil. */
/** Small pictures: a vault file's kept picture (a few KB), not the whole file. */
fun ImageRef.asModel(): Any = when {
    startsWith("content://") -> android.net.Uri.parse(this)
    su.afk.kemonos.vault.files.VaultPaths.isVirtual(this) -> su.afk.kemonos.vault.ui.VaultThumb(this)
    else -> File(this)
}

/** The whole picture, for cropping. */
fun ImageRef.asFullModel(): Any = when {
    su.afk.kemonos.vault.files.VaultPaths.isVirtual(this) -> su.afk.kemonos.vault.ui.VaultPicture(this)
    else -> asModel()
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名前") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

// ---- schedule -----------------------------------------------------------------------------

@Composable
private fun ScheduleTab(ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = rememberRememberedListState("wp-schedule", data.schedules.size + 3), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "interval") { IntervalCard(data.interval, vm::setInterval) }
            item(key = "times-title") {
                Text("決まった時刻に変える", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 6.dp, top = 8.dp))
            }
            if (!ui.exactAlarms && data.schedules.any { it.active }) {
                item(key = "exact") {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp)) {
                        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "時刻ちょうどに変えるには「アラームとリマインダー」の許可が必要です。許可しない場合は 1 分ほどずれることがあります。",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.exactAlarmIntent()?.let { runCatching { context.startActivity(it) } } }) { Text("許可する") }
                        }
                    }
                }
            }
            if (data.schedules.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "＋ で時刻を追加すると、その時刻に次の画像やほかのアルバムへ切り替えます。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(6.dp),
                    )
                }
            }
            items(data.schedules.sortedBy { it.hour * 60 + it.minute }, key = { it.id }) { schedule ->
                Card(
                    onClick = { vm.open(WpPage.EditSchedule(schedule, isNew = false)) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "%02d:%02d".format(schedule.hour, schedule.minute),
                                style = MaterialTheme.typography.titleLarge.merge(Numeric).copy(fontSize = 32.sp, fontWeight = FontWeight.Normal),
                                color = if (schedule.active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(ScheduleTimes.describe(schedule), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            actionLabel(schedule.action, data),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Switch(checked = schedule.active, onCheckedChange = { vm.toggleSchedule(schedule, it) })
                    }
                }
            }
        }
        FloatingActionButton(onClick = vm::newSchedule, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp)) {
            Icon(Icons.Default.Add, contentDescription = "時刻を追加")
        }
    }
}

fun actionLabel(action: WpAction, data: WpData): String = when (action) {
    WpAction.Next -> "次の壁紙"
    is WpAction.SwitchTo -> "「${WallpaperStore.nameOf(data, action.source)}」に切り替え"
}

private fun IntervalUnit.label() = when (this) {
    IntervalUnit.SECONDS -> "秒"
    IntervalUnit.MINUTES -> "分"
    IntervalUnit.HOURS -> "時間"
    IntervalUnit.DAYS -> "日"
}

@Composable
private fun IntervalCard(interval: WpInterval, onChange: (WpInterval) -> Unit) {
    var text by remember(interval.amount) { mutableStateOf(interval.amount.toString()) }
    var unitMenu by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(value = interval.enabled, role = Role.Checkbox, onValueChange = { onChange(interval.copy(enabled = it)) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = interval.enabled, onCheckedChange = null)
                Text("一定の時間ごとに変える", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp))
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { value ->
                        text = value.filter(Char::isDigit).take(4)
                        text.toIntOrNull()?.takeIf { it > 0 }?.let { onChange(interval.copy(amount = it)) }
                    },
                    singleLine = true,
                    enabled = interval.enabled,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.size(width = 110.dp, height = 60.dp),
                )
                Box {
                    TextButton(onClick = { unitMenu = true }, enabled = interval.enabled) { Text("${interval.unit.label()}ごと  ▾") }
                    DropdownMenu(expanded = unitMenu, onDismissRequest = { unitMenu = false }) {
                        IntervalUnit.entries.forEach { unit ->
                            DropdownMenuItem(text = { Text(unit.label()) }, onClick = { onChange(interval.copy(unit = unit)); unitMenu = false })
                        }
                    }
                }
            }
            Text(
                "この壁紙が使われている間だけ動きます。10 秒より短くはなりません。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

// ---- settings -----------------------------------------------------------------------------

@Composable
private fun SettingsTab(ui: WpUi, data: WpData, vm: WallpaperViewModel) {
    val s = data.settings
    Column(Modifier.fillMaxSize().verticalScroll(rememberRememberedScrollState("wp-settings")).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsCard("見た目") {
            Text("暗さ  ${s.dim}%", style = MaterialTheme.typography.bodyMedium.merge(Numeric))
            Slider(value = s.dim.toFloat(), onValueChange = { v -> vm.updateSettings { it.copy(dim = v.toInt()) } }, valueRange = 0f..90f)
            Text("壁紙の大きさ", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            Choice("画面に合わせる  ${ui.screenWidth} × ${ui.screenHeight} px", s.size == WpSize.FIXED) { vm.updateSettings { it.copy(size = WpSize.FIXED) } }
            Choice("横に広く、ページ移動で動かす  ${ui.screenHeight} × ${ui.screenHeight} px", s.size == WpSize.SCROLLABLE) { vm.updateSettings { it.copy(size = WpSize.SCROLLABLE) } }
            Text("収め方", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            Choice("画面いっぱいに（はみ出す所は切る）", s.scale == WpScale.FILL) { vm.updateSettings { it.copy(scale = WpScale.FILL) } }
            Choice("全体が見えるように（余白ができる）", s.scale == WpScale.FIT) { vm.updateSettings { it.copy(scale = WpScale.FIT) } }
            Check("余白に画像をぼかして敷く", s.blurBehindFit, enabled = s.scale == WpScale.FIT) { v -> vm.updateSettings { it.copy(blurBehindFit = v) } }
        }
        SettingsCard("切り替えるとき") {
            Check("画面のロックを解除したとき", s.changeOnUnlock) { v -> vm.updateSettings { it.copy(changeOnUnlock = v) } }
            Check("ホーム画面が表示されたとき", s.changeOnHomeShown) { v -> vm.updateSettings { it.copy(changeOnHomeShown = v) } }
            Check("ホーム画面が隠れたとき（画面オフ・アプリを開いたとき）", s.changeOnHomeHidden) { v -> vm.updateSettings { it.copy(changeOnHomeHidden = v) } }
            Check("順番ではなくランダムに選ぶ", s.random) { v -> vm.updateSettings { it.copy(random = v) } }
        }
        SettingsCard("ホーム画面のタップ") {
            Text(
                "ホーム画面の何もない所をタップして操作します（ホームアプリによっては使えません）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Check("ダブルタップで次の壁紙", s.doubleTapNext) { v -> vm.updateSettings { it.copy(doubleTapNext = v) } }
            Check("トリプルタップで次のアルバム・フォルダ", s.tripleTapNextSource) { v -> vm.updateSettings { it.copy(tripleTapNextSource = v) } }
        }
        if (!ui.ourWallpaperActive) {
            Button(onClick = vm::setAsWallpaper, modifier = Modifier.fillMaxWidth()) { Text("この壁紙を設定する") }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 6.dp))
            content()
        }
    }
}

@Composable
fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyMedium.merge(Numeric), modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
fun Check(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

