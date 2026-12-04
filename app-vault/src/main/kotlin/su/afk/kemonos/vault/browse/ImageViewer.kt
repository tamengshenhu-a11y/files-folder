package su.afk.kemonos.vault.browse

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Precision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.vault.ui.LocalFileImageLoader
import su.afk.kemonos.vault.ui.Numeric
import su.afk.kemonos.vault.ui.VaultPicture
import su.afk.kemonos.vault.ui.VaultThumb
import su.afk.kemonos.vault.ui.vaultParts
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Pictures of the current folder, in the list's order, one screen each.
 * Swipe between them; pinch or double-tap to zoom. A tap hides the bar.
 */
@Composable
fun ImageViewer(
    paths: List<String>,
    start: Int,
    onClose: () -> Unit,
    onOpenExternally: (String) -> Unit,
    onShare: (String) -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(onBack = onClose)
        val pager = rememberPagerState(initialPage = start.coerceIn(0, (paths.size - 1).coerceAtLeast(0))) { paths.size }
        var zoomed by remember { mutableStateOf(false) }
        var chrome by remember { mutableStateOf(true) }

        PrefetchNeighbours(pager, paths)

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                state = pager,
                userScrollEnabled = !zoomed,
                beyondViewportPageCount = 1,
                key = { paths[it] },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                ZoomableImage(
                    path = paths[page],
                    active = page == pager.currentPage,
                    onZoomChange = { if (page == pager.currentPage) zoomed = it },
                    onTap = { chrome = !chrome },
                )
            }

            AnimatedVisibility(visible = chrome, enter = fadeIn(), exit = fadeOut()) {
                val current = paths.getOrNull(pager.currentPage).orEmpty()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "閉じる", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            File(current).name,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                        Text(
                            "${pager.currentPage + 1} / ${paths.size}",
                            color = Color.White.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.bodySmall.merge(Numeric),
                        )
                    }
                    IconButton(onClick = { onShare(current) }) { Icon(Icons.Default.Share, "共有", tint = Color.White) }
                    IconButton(onClick = { onOpenExternally(current) }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, "ほかのアプリで開く", tint = Color.White)
                    }
                }
            }
        }
    }
}

/**
 * The next pictures' encrypted copies come ahead, one at a time, while this
 * one is looked at: a swipe then shows them with no wait. A new page stops
 * what is no longer near (a cut-off copy goes on later).
 *
 * @param wanted which of [paths] are worth fetching ahead (pictures, not an archive met on the way).
 */
@Composable
internal fun PrefetchNeighbours(
    pager: androidx.compose.foundation.pager.PagerState,
    paths: List<String>,
    wanted: (String) -> Boolean = { true },
) {
    val context = LocalContext.current
    LaunchedEffect(pager, paths) {
        snapshotFlow { pager.settledPage }.collectLatest { page ->
            val parts = vaultParts(context)
            for (step in PREFETCH) {
                val path = paths.getOrNull(page + step) ?: continue
                if (!VaultPaths.isVirtual(path) || !wanted(path)) continue
                val node = parts.root().nodeOf(path) ?: continue
                if (node.size > PREFETCH_MAX_BYTES || parts.cache().isLocal(node.id)) continue
                try {
                    parts.cache().local(node.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    /** Offline or gone: the page itself says so when it is reached. */
                }
            }
        }
    }
}

@Composable
internal fun ZoomableImage(
    path: String,
    active: Boolean,
    onZoomChange: (Boolean) -> Unit,
    onTap: () -> Unit,
) {
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var offset by remember(path) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    /**
     * Leaving a page zoomed would trap the next swipe; back to fit once it is
     * off screen. In an effect, not the composition body: writing state that
     * this composition just read would invalidate it again.
     */
    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = box.width * (s - 1f) / 2f
        val maxY = box.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            /** Only read by the gesture code, never in composition, so a layout-time write is safe. */
            .onSizeChanged { box = it }
            .pointerInput(path) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                            val center = Offset(size.width / 2f, size.height / 2f)
                            offset = clamp((center - tap) * 1.5f, scale)
                        }
                        onZoomChange(scale > 1f)
                    },
                )
            }
            .pointerInput(path) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pinching = event.changes.count { it.pressed } > 1
                        if (pinching || scale > 1f) {
                            val next = (scale * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                            offset = clamp(offset + event.calculatePan(), next)
                            scale = next
                            if (scale <= 1.01f) {
                                scale = 1f
                                offset = Offset.Zero
                            }
                            onZoomChange(scale > 1f)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        /**
         * Decoded at twice the screen, at most 4096 px: sharp when zoomed,
         * without running out of memory. Measured on the window, not this box:
         * the box grows and shrinks as the post viewer's bars come and go, and
         * a new size would be a new request (a flash while it decodes again).
         */
        val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
        val screen = max(window.width, window.height).takeIf { it > 0 }
            ?: with(density) { max(maxWidth.toPx(), maxHeight.toPx()).toInt() }
        val decode = min(4096, (screen * 2).coerceAtLeast(1))

        val context = LocalContext.current
        val vault = VaultPaths.isVirtual(path)
        /** Raised by "もう一度": a new request (not the failed one from memory). */
        var attempt by remember(path) { mutableIntStateOf(0) }
        var state by remember(path) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
        val request = remember(path, decode, attempt) {
            ImageRequest.Builder(context)
                .data(if (vault) VaultPicture(path) else File(path))
                .size(decode, decode)
                .precision(Precision.INEXACT)
                .apply { if (attempt > 0) memoryCacheKeyExtra("attempt", attempt.toString()) }
                .build()
        }
        val zoom = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }
        if (vault && state !is AsyncImagePainter.State.Success) {
            /** The small picture from the list while the whole one comes. */
            AsyncImage(
                model = VaultThumb(path),
                imageLoader = LocalFileImageLoader.current,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = zoom,
            )
        }
        AsyncImage(
            model = request,
            imageLoader = LocalFileImageLoader.current,
            contentDescription = File(path).name,
            contentScale = ContentScale.Fit,
            onState = { state = it },
            modifier = zoom,
        )
        when (val now = state) {
            is AsyncImagePainter.State.Loading -> if (vault) Fetching(path)
            is AsyncImagePainter.State.Error -> Column(
                Modifier.background(Color.Black.copy(alpha = 0.6f), MaterialTheme.shapes.medium).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("画像を開けませんでした", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Text(
                    reasonOf(now.result.throwable),
                    color = Color.White.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { attempt++ }) { Text("もう一度", color = Color.White) }
            }
            else -> Unit
        }
    }
}

/** How much of the encrypted copy has come, while the picture waits for it. */
@Composable
private fun Fetching(path: String) {
    val context = LocalContext.current
    val parts = remember { vaultParts(context) }
    val id = remember(path) { parts.root().nodeOf(path)?.id }
    val fetching by parts.cache().fetching.collectAsState()
    val progress = id?.let { fetching[it] }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (progress != null && progress.second > 0) {
            CircularProgressIndicator(progress = { (progress.first.toFloat() / progress.second).coerceIn(0f, 1f) }, color = Color.White, modifier = Modifier.size(40.dp))
            Text(
                "${progress.first * 100 / progress.second}%",
                color = Color.White,
                style = MaterialTheme.typography.bodySmall.merge(Numeric),
            )
        } else {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(40.dp))
        }
    }
}

private fun reasonOf(error: Throwable): String = when (error) {
    is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException -> "通信を確かめてください"
    is su.afk.kemonos.vault.drive.DriveLimitReached -> "Google ドライブの 1 日の上限に近いため、しばらく読み込みを止めています"
    is java.io.IOException -> error.message?.let { "読み込みが中断しました（$it）" } ?: "読み込みが中断しました"
    else -> "この形式は表示できません"
}

/** Pages read ahead, nearest first (forward is the usual way). */
private val PREFETCH = listOf(1, 2, -1)

/** Larger files are not read ahead (a video's worth of data for a swipe that may not come). */
private const val PREFETCH_MAX_BYTES = 40L * 1024 * 1024

private const val MAX_ZOOM = 6f
