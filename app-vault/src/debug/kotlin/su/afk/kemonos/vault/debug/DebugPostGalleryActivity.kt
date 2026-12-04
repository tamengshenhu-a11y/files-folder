package su.afk.kemonos.vault.debug

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import su.afk.kemonos.ui.scroll.AppScrollMemory
import su.afk.kemonos.ui.scroll.LocalScrollMemory
import su.afk.kemonos.vault.browse.NoticeBar
import su.afk.kemonos.vault.browse.PostColumns
import su.afk.kemonos.vault.browse.PostFiles
import su.afk.kemonos.vault.browse.PostGrid
import su.afk.kemonos.vault.browse.PostViewer
import su.afk.kemonos.vault.browse.PostViewerState
import su.afk.kemonos.vault.browse.TrashNotice
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.store.TrashResult
import su.afk.kemonos.vault.store.VNode
import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.Listing
import su.afk.kemonos.vault.ui.AppTheme
import su.afk.kemonos.vault.ui.FileImages
import su.afk.kemonos.vault.ui.LevelBar
import su.afk.kemonos.vault.ui.LocalFileImageLoader
import java.io.File

/**
 * Debug builds only: the post screens (tiles and the full-size viewer) on
 * plain files, for checks on an emulator without a vault. State is held here
 * the way BrowseViewModel holds it, with the same [PostFiles] rules.
 *
 *   adb push <dir> /data/local/tmp/debug-post
 *   adb shell run-as su.afk.pfile.vault cp -r /data/local/tmp/debug-post files/
 *   adb shell am start -n su.afk.pfile.vault/su.afk.kemonos.vault.debug.DebugPostGalleryActivity
 *   ... --es open 03.jpg   (straight into the viewer at that file, as a tap in a folder's strip does)
 *   ... --es pinch out|in   (on the running screen: two fingers apart or together, through the window's
 *       own touch dispatch, as the touch screen sends them; adb input has one finger only)
 *   ... --es notice <drive folder id>   (the browse screen's notice for a folder Drive kept, with "ドライブで開く")
 *
 * Column changes, the file on screen and the actions go to logcat, tag PfilePostDebug.
 */
class DebugPostGalleryActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("pinch")?.let { pinch(out = it == "out") }
    }

    /** Two fingers around the middle of the grid, moving apart ([out]) or together over 12 frames. */
    private fun pinch(out: Boolean) {
        val view = window.decorView
        val cx = view.width / 2f
        val cy = view.height * 0.55f
        val from = if (out) 150f else 600f
        val to = if (out) 600f else 150f
        val steps = 12
        val down = android.os.SystemClock.uptimeMillis()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        fun event(action: Int, half: Float, count: Int = 2): android.view.MotionEvent {
            val props = Array(count) { i ->
                android.view.MotionEvent.PointerProperties().apply { id = i; toolType = android.view.MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = Array(count) { i ->
                android.view.MotionEvent.PointerCoords().apply { x = cx; y = cy + if (i == 0) -half else half; pressure = 1f; size = 1f }
            }
            return android.view.MotionEvent.obtain(
                down, android.os.SystemClock.uptimeMillis(), action, count, props, coords,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
        }
        fun send(e: android.view.MotionEvent) {
            view.dispatchTouchEvent(e)
            e.recycle()
        }
        val second = 1 shl android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(event(android.view.MotionEvent.ACTION_DOWN, from, count = 1))
        send(event(android.view.MotionEvent.ACTION_POINTER_DOWN or second, from))
        for (i in 1..steps) {
            handler.postDelayed({ send(event(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * i / steps)) }, 16L * i)
        }
        handler.postDelayed({
            send(event(android.view.MotionEvent.ACTION_POINTER_UP or second, to))
            send(event(android.view.MotionEvent.ACTION_UP, to, count = 1))
            Log.i(TAG, "pinch ${if (out) "out" else "in"} sent")
        }, 16L * steps + 40)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        /** Internal: files adb puts in the app's external folder are not visible to the app itself. */
        val dir = File(filesDir, "debug-post")
        val openName = intent.getStringExtra("open")
        val noticeFolder = intent.getStringExtra("notice")
        setContent {
            AppTheme {
                CompositionLocalProvider(
                    LocalFileImageLoader provides FileImages.get(this),
                    LocalScrollMemory provides AppScrollMemory.get(this),
                ) {
                    Gallery(dir, openName, noticeFolder)
                }
            }
        }
    }
}

private const val TAG = "PfilePostDebug"

@Composable
private fun Gallery(dir: File, openName: String?, noticeFolder: String?) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("debug_post", Context.MODE_PRIVATE) }
    val direct = remember {
        dir.listFiles().orEmpty().map {
            Entry(it.path, it.name, it.isDirectory, it.length(), it.lastModified(), if (it.isDirectory) it.list()?.size ?: 0 else -1)
        }
    }
    var levels by remember { mutableStateOf(LevelSettings()) }
    var columns by remember { mutableIntStateOf(PostColumns.clamp(prefs.getInt("columns", PostColumns.DEFAULT))) }
    var viewer by remember { mutableStateOf<PostViewerState?>(null) }
    var focus by remember { mutableStateOf<String?>(null) }
    val setting = levels[Level.FILES]
    val entries = Listing.arrange(direct, setting.order, setting.filter)

    fun open(file: Entry, fromGrid: Boolean) {
        Log.i(TAG, "open ${file.name} fromGrid=$fromGrid")
        viewer = PostViewerState(
            folderPath = dir.path,
            folderName = dir.name,
            level = Level.FILES,
            files = PostFiles.arrange(direct, levels[Level.FILES], mustShow = file.path),
            current = file.path,
            extensions = Listing.extensionsIn(direct),
            total = direct.count { !it.isDirectory },
            fromGrid = fromGrid,
        )
    }

    fun update(transform: (LevelSetting) -> LevelSetting) {
        levels = levels.with(Level.FILES, transform(levels[Level.FILES]))
        viewer?.let { v ->
            val files = PostFiles.arrange(direct, levels[Level.FILES])
            viewer = v.copy(files = files, current = PostFiles.keep(v.files, v.current, files))
            Log.i(TAG, "order ${files.joinToString(",") { it.name }} current=${File(viewer!!.current).name}")
        }
    }

    fun toggle(ext: String) = update { s -> s.copy(extensions = if (ext in s.extensions) s.extensions - ext else s.extensions + ext) }

    LaunchedEffect(Unit) {
        openName?.let { name -> direct.firstOrNull { it.name == name }?.let { open(it, fromGrid = false) } }
    }

    var notice by remember {
        mutableStateOf(noticeFolder?.let {
            TrashNotice.of(
                "kurokawabind", false,
                TrashResult(
                    listOf(VNode(it, "root", "kurokawabind", folder = true)),
                    DriveHttpException(403, "appNotAuthorizedToChild", "Drive 403 appNotAuthorizedToChild"),
                    moved = 4969,
                ),
            )
        })
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Text(
            "debug: 投稿 ${dir.name}（${direct.size} 件）",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.statusBarsPadding().padding(16.dp),
        )
        notice?.let { text ->
            NoticeBar(text, noticeFolder, onDismiss = {
                Log.i(TAG, "notice closed")
                notice = null
            })
        }
        LevelBar(
            level = Level.FILES,
            all = levels,
            levels = Level.entries.toList(),
            extensions = Listing.extensionsIn(direct),
            onPick = { key -> update { it.pick(key) } },
            onToggleExtension = ::toggle,
            onClearFilter = { update { it.copy(extensions = emptySet(), query = "") } },
            onApplyBelow = {},
            onReset = { update { LevelSetting() } },
        )
        PostGrid(
            entries = entries,
            columns = columns,
            onColumns = {
                Log.i(TAG, "columns $it")
                columns = it
                prefs.edit().putInt("columns", it).apply()
            },
            badges = emptyMap(),
            memoryKey = "debug|post-grid",
            ready = entries.isNotEmpty(),
            memory = AppScrollMemory.get(context),
            focus = focus,
            onFocusShown = {
                Log.i(TAG, "focus shown $focus")
                focus = null
            },
            onOpen = { entry -> if (!entry.isDirectory) open(entry, fromGrid = true) else Log.i(TAG, "folder ${entry.name}") },
        )
    }

    viewer?.let { v ->
        PostViewer(
            viewer = v,
            levels = levels,
            presentLevels = Level.entries.toList(),
            badges = emptyMap(),
            onCurrent = { path ->
                Log.i(TAG, "current ${File(path).name}")
                viewer = viewer?.copy(current = path)
            },
            onClose = {
                Log.i(TAG, "close at ${File(v.current).name}")
                focus = v.current.takeIf { v.fromGrid }
                viewer = null
            },
            onPick = { key -> update { it.pick(key) } },
            onToggleExtension = ::toggle,
            onClearFilter = { update { it.copy(extensions = emptySet(), query = "") } },
            onApplyBelow = {},
            onReset = { update { LevelSetting() } },
            onAction = { entry ->
                Log.i(TAG, "action ${PostFiles.actionLabel(entry)} ${entry.name}")
                Toast.makeText(context, "${PostFiles.actionLabel(entry)}: ${entry.name}", Toast.LENGTH_SHORT).show()
            },
            onShare = { entry -> Log.i(TAG, "share ${entry.name}") },
            onOpenExternally = { entry -> Log.i(TAG, "external ${entry.name}") },
        )
    }
}
