package su.afk.kemonos.pawchive.posts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.download.FileTypeDialog
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.fileKindCounts
import su.afk.kemonos.pawchive.settings.ThumbSize
import su.afk.kemonos.pawchive.ui.PawRemoteImage
import su.afk.kemonos.pawchive.ui.prefetchThumbs
import su.afk.kemonos.ui.imageLoader.LocalAppImageLoader
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.ui.presenter.baseScreen.CenterBackTopBar
import su.afk.kemonos.ui.uiUtils.format.buildThumbnailUrl

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun PostsScreen(
    state: PostsState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenPost: (PostDomain) -> Unit,
    onDownloadPost: (PostDomain, Set<PawFileKind>) -> Unit,
) {
    var pending by remember { mutableStateOf<PostDomain?>(null) }
    val listState = rememberLazyListState()

    pending?.let { post ->
        FileTypeDialog(
            title = stringResource(R.string.paw_download_title_post),
            initial = state.defaultKinds,
            onConfirm = { kinds ->
                onDownloadPost(post, kinds)
                pending = null
            },
            onDismiss = { pending = null },
        )
    }

    val imageLoader = LocalAppImageLoader.current
    val context = LocalContext.current
    val resolver = LocalDomainResolver.current
    LaunchedEffect(listState, state.posts, state.thumb, resolver) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { index ->
                val upcoming = state.posts
                    .drop(index)
                    .take(6)
                    .mapNotNull { it.thumbnailUrl(resolver) }
                prefetchThumbs(imageLoader, context, upcoming, state.thumb.decodePx)
            }
    }

    LaunchedEffect(listState, state.posts.size, state.endReached) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .distinctUntilChanged()
            .collect { index ->
                if (index != null && state.posts.isNotEmpty() && index >= state.posts.lastIndex - 3) {
                    onLoadMore()
                }
            }
    }

    Scaffold(
        topBar = {
            CenterBackTopBar(
                title = state.creatorName.ifBlank { stringResource(R.string.paw_untitled) },
                onBack = onBack,
            )
        },
    ) { padding ->
        PullToRefreshBox(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            isRefreshing = state.loading,
            onRefresh = onRefresh,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item {
                    Text(
                        text = stringResource(R.string.paw_posts_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                state.error?.let { error ->
                    item {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(error, color = MaterialTheme.colorScheme.error)
                            Button(onClick = onRefresh) {
                                Text(stringResource(R.string.paw_retry))
                            }
                        }
                    }
                }

                if (state.message != null) {
                    item {
                        Text(
                            text = stringResource(R.string.paw_download_started),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }

                if (!state.loading && state.posts.isEmpty() && state.error == null) {
                    item {
                        Text(
                            text = stringResource(R.string.paw_posts_empty),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }

                itemsIndexed(
                    items = state.posts,
                    key = { _, post -> post.id },
                    contentType = { _, _ -> "post" },
                ) { _, post ->
                    PostRow(
                        post = post,
                        thumb = state.thumb,
                        onOpen = { onOpenPost(post) },
                        onDownload = { pending = post },
                    )
                    HorizontalDivider()
                }

                if (state.loadingMore) {
                    item {
                        CircularProgressIndicator(modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PostRow(
    post: PostDomain,
    thumb: ThumbSize,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
) {
    val preview = postPreviewText(post)
    val counts = post.fileKindCounts()
    val summary = counts.entries
        .sortedBy { it.key.ordinal }
        .joinToString(" · ") { (kind, count) ->
            "$count ${kind.name.lowercase()}"
        }
    val resolver = LocalDomainResolver.current
    val thumbUrl = remember(resolver, post) { post.thumbnailUrl(resolver) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onDownload)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PawRemoteImage(
            url = thumbUrl,
            contentDescription = stringResource(R.string.paw_post_thumb),
            placeholder = Icons.Outlined.Image,
            decodePx = thumb.decodePx,
            modifier = Modifier
                .size(thumb.viewDp.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Column(modifier = Modifier.padding(start = 12.dp)) {
        Text(
            text = post.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.paw_untitled),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val date = (post.published ?: post.added).orEmpty().take(10)
        if (date.isNotBlank() || summary.isNotBlank()) {
            Text(
                text = listOf(date, summary).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (preview.isNotBlank()) {
            Text(
                text = preview,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        }
    }
}

private fun PostDomain.thumbnailUrl(resolver: IDomainResolver): String? {
    val path = firstPostImagePath(this) ?: return null
    return buildThumbnailUrl(
        imageBaseUrl = resolver.imageBaseUrlByService(service),
        path = path,
        scheme = resolver.mediaUrlSchemeByService(service),
    )
}
