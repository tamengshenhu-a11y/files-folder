package su.afk.kemonos.vault.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import coil3.decode.BitmapFactoryDecoder
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import su.afk.kemonos.vault.files.FormatFamily
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

fun formatSize(bytes: Long): String = when {
    bytes < 0 -> "…"
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}

/** Decimal gigabytes, as Google states its limits (750 GB = 750,000,000,000 bytes). */
fun formatDecimalGb(bytes: Long): String = if (bytes < 10_000_000_000) "%.2f GB".format(bytes / 1e9) else "%.0f GB".format(bytes / 1e9)

private val sameYear = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
private val otherYear = SimpleDateFormat("yyyy/M/d", Locale.JAPAN)

fun formatDate(ms: Long): String {
    if (ms <= 0) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    return if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)) sameYear.format(Date(ms)) else otherYear.format(Date(ms))
}

enum class TileBadge { NONE, LOCKED, DONE }

/**
 * The leading square of a row: a thumbnail for pictures and videos, otherwise
 * the extension in the format's colour. Archives get a notch with their state.
 */
@Composable
fun FormatTile(
    file: File?,
    extension: String,
    family: FormatFamily?,
    isDirectory: Boolean,
    size: Dp,
    modifier: Modifier = Modifier,
    badge: TileBadge = TileBadge.NONE,
    /** Rounding of the corners; a photo grid uses less than a list's icon. */
    corner: Dp = size / 6,
) {
    val shape = RoundedCornerShape(corner)
    Box(modifier.size(size)) {
        when {
            isDirectory -> Box(
                Modifier.fillMaxSize().clip(shape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(size * 0.5f),
                )
            }
            /** A vault file: the small picture kept in its encrypted head, whatever the format. */
            file != null && su.afk.kemonos.vault.files.VaultPaths.isVirtual(file) &&
                (family == FormatFamily.IMAGE || family == FormatFamily.GIF || family == FormatFamily.VIDEO ||
                    su.afk.kemonos.vault.layers.LayerFiles.isLayeredName(file.name)) ->
                Thumbnail(file, extension, family, size, shape)
            file != null && (family == FormatFamily.IMAGE || family == FormatFamily.GIF || family == FormatFamily.VIDEO) ->
                Thumbnail(file, extension, family, size, shape)
            file != null && su.afk.kemonos.vault.layers.LayerFiles.isLayeredName(file.name) ->
                LayeredThumbnail(file, extension, family, size, shape)
            else -> ExtensionBlock(extension, family, size, shape, raised = badge != TileBadge.NONE)
        }
        if (badge != TileBadge.NONE) {
            /**
             * A notch cut out of the corner in the surface colour, holding the
             * state icon in the state colour. A filled amber notch on an amber
             * zip tile would vanish; a cut-out reads on every tile colour.
             */
            val status = LocalStatusColors.current
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.44f)
                    .clip(RoundedCornerShape(topStart = size / 5, bottomEnd = size / 6))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (badge == TileBadge.LOCKED) Icons.Default.Lock else Icons.Default.Check,
                    contentDescription = if (badge == TileBadge.LOCKED) "パスワード付き" else "解凍済み",
                    tint = if (badge == TileBadge.LOCKED) status.locked else status.done,
                    modifier = Modifier.size(size * 0.28f),
                )
            }
        }
    }
}

/** @param raised moves the label up so a corner notch does not cover it. */
@Composable
private fun ExtensionBlock(extension: String, family: FormatFamily?, size: Dp, shape: RoundedCornerShape, raised: Boolean = false) {
    Box(
        Modifier.fillMaxSize().clip(shape).background(formatColor(family))
            .padding(bottom = if (raised) size * 0.28f else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        val label = extension.ifEmpty { "file" }.take(5)
        Text(
            text = label,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * if (label.length <= 3) 0.3f else 0.24f).sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun Thumbnail(file: File, extension: String, family: FormatFamily?, size: Dp, shape: RoundedCornerShape) {
    val context = LocalContext.current
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val request = remember(file, px, family) {
        ImageRequest.Builder(context)
            .data(if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(file)) VaultThumb(file.path) else file)
            .size(px, px)
            .precision(Precision.INEXACT)
            .crossfade(false)
            /**
             * Small pictures in the GPU's memory: drawn without copying for
             * each frame of a scroll, and out of the app's own memory, so
             * more of them stay cached (the loader keeps software bitmaps for
             * the zoom viewer only).
             */
            .allowHardware(true)
            /** A list full of moving GIFs is heavy; the first frame is enough here. */
            .apply { if (family == FormatFamily.GIF) decoderFactory(BitmapFactoryDecoder.Factory()) }
            .build()
    }
    /**
     * The extension block sits underneath as placeholder and fallback, so a
     * file that fails to decode still shows what it is. AsyncImage rather than
     * SubcomposeAsyncImage: no subcomposition per row in long lists.
     */
    Box(Modifier.fillMaxSize().clip(shape)) {
        ExtensionBlock(extension, family, size, shape)
        AsyncImage(
            model = request,
            imageLoader = LocalFileImageLoader.current,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * PSD and CLIP: the picture saved in the file (the same small picture the
 * Edit list shows), with the format named in a corner so it still reads as a
 * layered file and not a plain image.
 */
@Composable
private fun LayeredThumbnail(file: File, extension: String, family: FormatFamily?, size: Dp, shape: RoundedCornerShape) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, file.path) {
        value = su.afk.kemonos.vault.layers.LayerThumbs.load(context, file)?.asImageBitmap()
    }
    Box(Modifier.fillMaxSize().clip(shape)) {
        ExtensionBlock(extension, family, size, shape)
        image?.let { picture ->
            Image(
                picture,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().background(Color(0xFFEDEDED)),
            )
            if (size >= 40.dp) {
                Text(
                    extension.uppercase(),
                    color = Color.White,
                    fontSize = (size.value / 7f).coerceIn(9f, 13f).sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(bottomEnd = size / 8))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}

/**
 * A link another app can read: vault files through [su.afk.kemonos.vault.store.VaultProvider]
 * (decrypted as they are read), other files through the FileProvider.
 */
fun uriFor(context: Context, file: File): android.net.Uri? {
    if (!su.afk.kemonos.vault.files.VaultPaths.isVirtual(file)) {
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }
    val node = vaultParts(context).root().nodeOf(file)
    if (node == null) {
        Toast.makeText(context, "保管庫にこのファイルが見つかりません（再読み込みしてください）", Toast.LENGTH_SHORT).show()
        return null
    }
    return su.afk.kemonos.vault.store.VaultProvider.uriFor(context, node.id, node.name)
}

/** Hands a file to another app: video players, PDF readers, art apps. */
fun openExternally(context: Context, file: File, chooser: Boolean = false) {
    val uri = uriFor(context, file) ?: return
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(if (chooser) Intent.createChooser(view, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else view)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "この形式を開けるアプリが見つかりません", Toast.LENGTH_SHORT).show()
    }
}

fun shareFile(context: Context, file: File) {
    val uri = uriFor(context, file) ?: return
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Shown instead of a list while all-files access is off. */
@Composable
fun AccessNeeded(rootPath: String, onGrant: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("ファイルへのアクセスを許可してください", style = MaterialTheme.typography.titleLarge)
        Text(
            "ダウンロードしたファイルは $rootPath にあります。" +
                "中を表示して解凍するには、Android の「すべてのファイルへのアクセス」が必要です。" +
                "このアプリが読むのはこのフォルダの中だけです。",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp, bottom = 24.dp),
        )
        Button(onClick = onGrant, modifier = Modifier.fillMaxWidth()) { Text("設定でアクセスを許可") }
    }
}

/** An empty list says what would fill it. */
@Composable
fun EmptyNote(title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 48.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (action != null) Box(Modifier.padding(top = 16.dp)) { action() }
    }
}
