package su.afk.kemonos.browseextract.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Wallpaper
import su.afk.kemonos.browseextract.wallpaper.WallpaperScreen
import su.afk.kemonos.browseextract.wallpaper.WallpaperViewModel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import su.afk.kemonos.browseextract.browse.BrowseScreen
import su.afk.kemonos.browseextract.browse.BrowseViewModel
import su.afk.kemonos.browseextract.extract.ExtractScreen
import su.afk.kemonos.browseextract.extract.ExtractViewModel
import su.afk.kemonos.browseextract.extract.UnpackDialog
import su.afk.kemonos.browseextract.extract.UnpackViewModel
import su.afk.kemonos.browseextract.ui.AppTheme
import su.afk.kemonos.browseextract.ui.FileImages
import su.afk.kemonos.browseextract.ui.LocalFileImageLoader
import su.afk.kemonos.navigation.tab.BottomTab
import su.afk.kemonos.pawchive.shell.PawShell
import su.afk.kemonos.pawchive.storage.PawStorage

enum class Menu(val label: String, val icon: ImageVector) {
    BROWSE("閲覧", Icons.Default.FolderOpen),
    EXTRACT("解凍", Icons.Default.Unarchive),
    EDIT("編集", Icons.Default.Layers),
    DOWNLOAD("ダウンロード", Icons.Default.Download),
    WALLPAPER("壁紙", Icons.Default.Wallpaper),
}

@Composable
fun AppShell(pawShell: PawShell) {
    val context = LocalContext.current
    AppTheme {
        CompositionLocalProvider(
            LocalFileImageLoader provides FileImages.get(context),
            su.afk.kemonos.ui.scroll.LocalScrollMemory provides su.afk.kemonos.ui.scroll.AppScrollMemory.get(context),
        ) {
            pawShell.Providers {
                var menu by rememberSaveable { mutableStateOf(Menu.BROWSE) }
                val browseVm: BrowseViewModel = hiltViewModel()
                val extractVm: ExtractViewModel = hiltViewModel()
                val unpackVm: UnpackViewModel = hiltViewModel()
                val downloadVm: DownloadControlViewModel = hiltViewModel()
                val wallpaperVm: WallpaperViewModel = hiltViewModel()
                val editVm: su.afk.kemonos.browseextract.layers.EditViewModel = hiltViewModel()
                val edit by editVm.state.collectAsStateWithLifecycle()
                val browse by browseVm.state.collectAsStateWithLifecycle()
                val extract by extractVm.state.collectAsStateWithLifecycle()
                val dialog by unpackVm.dialog.collectAsStateWithLifecycle()

                /**
                 * The menu on screen looks at the disk again when it is opened and
                 * each time the app comes back: files may have been moved, unpacked
                 * or downloaded meanwhile, and access may have been granted. Menus
                 * not on screen wait until they are opened.
                 */
                LifecycleResumeEffect(menu) {
                    when (menu) {
                        Menu.EXTRACT -> extractVm.onResume()
                        Menu.BROWSE -> browseVm.onResume()
                        Menu.DOWNLOAD -> downloadVm.onResume()
                        Menu.EDIT -> editVm.onResume()
                        Menu.WALLPAPER -> Unit
                    }
                    onPauseOrDispose { }
                }

                /** A finished download's folder tapped in the progress list opens here, in Browse. */
                LaunchedEffect(downloadVm) {
                    downloadVm.folderRequests.collect { folder ->
                        browseVm.show(folder)
                        menu = Menu.BROWSE
                    }
                }

                /** Back from another menu's top level goes to Browse first, then out of the app. */
                BackHandler(enabled = menu != Menu.BROWSE) { menu = Menu.BROWSE }

                val grant = { PawStorage.manageAccessIntent(context)?.let { context.startActivity(it) } ; Unit }
                val holder = rememberSaveableStateHolder()

                Scaffold(
                    contentWindowInsets = WindowInsets(0),
                    bottomBar = {
                        /** A file open in Edit gets the whole screen: picture and layers need the room. */
                        if (menu != Menu.EDIT || edit.editor == null) NavigationBar {
                            Menu.entries.forEach { item ->
                                NavigationBarItem(
                                    selected = menu == item,
                                    onClick = {
                                        if (menu == item && item == Menu.BROWSE) browseVm.goTo(0)
                                        menu = item
                                    },
                                    icon = { Icon(item.icon, contentDescription = null) },
                                    label = { Text(item.label) },
                                )
                            }
                        }
                    },
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                        holder.SaveableStateProvider(menu.name) {
                            when (menu) {
                                Menu.BROWSE -> BrowseScreen(
                                    state = browse,
                                    vm = browseVm,
                                    onUnpack = unpackVm::open,
                                    onGrantAccess = grant,
                                    onAddWallpaperFolder = { path -> wallpaperVm.controller.store.addFolder(path) },
                                    onEditLayers = { file ->
                                        editVm.open(file)
                                        menu = Menu.EDIT
                                    },
                                )
                                Menu.EXTRACT -> ExtractScreen(
                                    state = extract,
                                    vm = extractVm,
                                    onUnpack = unpackVm::open,
                                    onGrantAccess = grant,
                                )
                                Menu.EDIT -> su.afk.kemonos.browseextract.layers.EditScreen(edit, editVm, onGrantAccess = grant)
                                Menu.DOWNLOAD -> DownloadPane(pawShell, downloadVm, onGrantAccess = grant)
                                Menu.WALLPAPER -> WallpaperScreen(wallpaperVm)
                            }
                        }
                    }
                }

                dialog?.let { state ->
                    UnpackDialog(
                        state = state,
                        rootPath = browse.rootPath,
                        onPassword = unpackVm::setPassword,
                        onLayout = unpackVm::setLayout,
                        onFlatten = unpackVm::setFlatten,
                        onDelete = unpackVm::setDelete,
                        onRename = unpackVm::setRename,
                        onStart = unpackVm::start,
                        onCancel = unpackVm::cancel,
                        onRetry = unpackVm::retry,
                        onDismiss = unpackVm::dismiss,
                        onOpenFolder = { folder ->
                            unpackVm.dismiss()
                            browseVm.show(folder)
                            menu = Menu.BROWSE
                        },
                    )
                }

                /**
                 * No Pawchive storage prompt here: its move goes to
                 * /storage/emulated/0/KemonosPawchive and would take the other
                 * app's downloads still in progress. Browse and Unpack ask for
                 * access themselves, and move leftovers into the save folder.
                 */
            }
        }
    }
}

private fun BottomTab.japaneseLabel() = when (this) {
    BottomTab.PROFILE -> "アカウント"
    BottomTab.POSTS -> "進行状況"
    else -> "作者"
}

/**
 * The Pawchive build as it is, with its three tabs moved to the top so they
 * do not stack on this app's own bottom bar.
 */
@Composable
private fun DownloadPane(pawShell: PawShell, control: DownloadControlViewModel, onGrantAccess: () -> Unit) {
    val activity by control.activity.collectAsStateWithLifecycle()
    val stopping by control.stopping.collectAsStateWithLifecycle()
    val hasAccess by control.hasAccess.collectAsStateWithLifecycle()
    val rootName by control.rootName.collectAsStateWithLifecycle()
    val driveWaiting by control.driveWaiting.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            val tabs = PawShell.VISIBLE_TABS
            SecondaryTabRow(
                selectedTabIndex = tabs.indexOf(pawShell.currentTab).coerceAtLeast(0),
                modifier = Modifier.statusBarsPadding(),
            ) {
                tabs.forEach { tab ->
                    Tab(
                        selected = pawShell.currentTab == tab,
                        onClick = { pawShell.selectTab(tab) },
                        text = { Text(tab.japaneseLabel()) },
                    )
                }
            }
        }
        if (!hasAccess) AccessBar(rootName = rootName, onGrant = onGrantAccess)
        DriveWaitingBar(count = driveWaiting) {
            context.startActivity(su.afk.kemonos.browseextract.drive.DriveAccountsActivity.intent(context, prompt = true))
        }
        DownloadActivityBar(activity = activity, stopping = stopping, onStop = control::stopEverything)
        pawShell.Embedded(
            modifier = Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars),
            tabBar = { _, _ -> },
        )
    }
}
