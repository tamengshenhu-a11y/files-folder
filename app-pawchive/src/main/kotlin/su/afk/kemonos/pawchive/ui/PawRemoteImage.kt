package su.afk.kemonos.pawchive.ui

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import su.afk.kemonos.ui.imageLoader.LocalAppImageLoader

/**
 * Картинка списка. Декодируется в заданный размер, без перекрёстного затухания:
 * на быстрой прокрутке затухание только добавляет кадры.
 */
@Composable
internal fun PawRemoteImage(
    url: String?,
    contentDescription: String?,
    placeholder: ImageVector,
    decodePx: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNullOrBlank()) {
            Icon(placeholder, contentDescription = contentDescription)
            return
        }

        val painter = rememberAsyncImagePainter(
            model = thumbRequest(context, url, decodePx),
            imageLoader = LocalAppImageLoader.current,
        )
        val state by painter.state.collectAsStateWithLifecycle()

        if (state is AsyncImagePainter.State.Success) {
            Image(
                painter = painter,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(placeholder, contentDescription = contentDescription)
        }
    }
}

internal fun thumbRequest(context: Context, url: String, decodePx: Int): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .size(Size(decodePx, decodePx))
        .crossfade(false)
        .build()

internal fun prefetchThumbs(loader: ImageLoader, context: Context, urls: List<String>, decodePx: Int) {
    urls.forEach { url ->
        loader.enqueue(thumbRequest(context, url, decodePx))
    }
}
