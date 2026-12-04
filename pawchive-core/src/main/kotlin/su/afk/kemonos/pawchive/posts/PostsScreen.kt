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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import su.afk.kemonos.ui.scroll.rememberRememberedListState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun PostsScreen(
    state: PostsState,
    /** Под каким именем помнить место в списке (свой у каждого автора). */
    memoryKey: String = "",
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenPost: (PostDomain) -> Unit,
    onDownloadPost: (PostDomain, Set<PawFileKind>) -> Unit,
    onStartSelecting: () -> Unit = {},
    onStopSelecting: () -> Unit = {},
    onToggleSelected: (PostDomain) -> Unit = {},
    onSelectAll: () -> Unit = {},
    onDownloadSelected: (Set<PawFileKind>) -> Unit = {},
    onLevelPick: (su.afk.kemonos.pawchive.levels.PawSortKey) -> Unit = {},
    onLevelQuery: (String) -> Unit = {},
    onLevelReset: () -> Unit = {},
    onAskForget: () -> Unit = {},
    onConfirmForget: () -> Unit = {},
    onDismissForget: () -> Unit = {},
) {
    state.forget?.let { step -> ForgetDialog(step, state.creatorName, onConfirmForget, onDismissForget) }
    var pending by remember { mutableStateOf<PostDomain?>(null) }
    var pendingBatch by remember { mutableStateOf(false) }
    val level = state.level
    val listState = rememberRememberedListState(
        "paw-posts|$memoryKey" + (level?.setting?.let { "|${it.key}${it.ascending}|${it.query.trim()}" } ?: ""),
        state.shown.size + 1,
        ready = state.shown.isNotEmpty(),
    )

    BackHandler(enabled = state.selecting) { onStopSelecting() }

    if (pendingBatch) {
        FileTypeDialog(
            title = stringResource(R.string.paw_download_title_selected, state.selected.size),
            initial = state.defaultKinds,
            choices = state.kindChoices,
            onConfirm = { kinds ->
                onDownloadSelected(kinds)
                pendingBatch = false
            },
            onDismiss = { pendingBatch = false },
        )
    }

    pending?.let { post ->
        FileTypeDialog(
            title = stringResource(R.string.paw_download_title_post),
            initial = state.defaultKinds,
            choices = state.kindChoices,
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
    LaunchedEffect(listState, state.shown, state.thumb, resolver) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { index ->
                val upcoming = state.shown
                    .drop(index)
                    .take(6)
                    .mapNotNull { it.thumbnailUrl(resolver) }
                prefetchThumbs(imageLoader, context, upcoming, state.thumb.decodePx)
            }
    }

    /**
     * Дальше по ленте — у конца показанного списка. С фильтром уровня показано
     * меньше, чем загружено: тогда лента дочитывается, пока не кончится.
     */
    LaunchedEffect(listState, state.shown.size, state.posts.size, state.endReached) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .distinctUntilChanged()
            .collect { index ->
                if (index != null && state.posts.isNotEmpty() && index >= state.shown.lastIndex - 3) {
                    onLoadMore()
                }
            }
    }

    Scaffold(
        topBar = {
            if (state.selecting) {
                CenterBackTopBar(
                    title = stringResource(R.string.paw_selected_count, state.selected.size),
                    onBack = onStopSelecting,
                    actions = {
                        IconButton(onClick = onSelectAll) {
                            Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.paw_select_all))
                        }
                    },
                )
            } else {
                CenterBackTopBar(
                    title = state.creatorName.ifBlank { stringResource(R.string.paw_untitled) },
                    onBack = onBack,
                    actions = {
                        IconButton(onClick = onAskForget) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = stringResource(R.string.paw_forget_action))
                        }
                        IconButton(onClick = onStartSelecting) {
                            Icon(Icons.Default.Checklist, contentDescription = stringResource(R.string.paw_select_posts))
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (state.selecting) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.paw_selecting_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        Button(onClick = { pendingBatch = true }, enabled = state.selected.isNotEmpty()) {
                            Text(stringResource(R.string.paw_download_selected, state.selected.size))
                        }
                    }
                }
            }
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

                if (level != null) {
                    item(key = "level", contentType = "level") {
                        PostsLevelHeader(
                            ui = level,
                            shown = state.shown.size,
                            loaded = state.posts.size,
                            onPick = onLevelPick,
                            onQuery = onLevelQuery,
                            onReset = onLevelReset,
                        )
                    }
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

                state.forgotten?.let { removed ->
                    item {
                        Text(
                            text = stringResource(R.string.paw_forget_done, removed),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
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
                    items = state.shown,
                    key = { _, post -> post.id },
                    contentType = { _, _ -> "post" },
                ) { _, post ->
                    PostRow(
                        post = post,
                        thumb = state.thumb,
                        selecting = state.selecting,
                        selected = post.id in state.selected,
                        downloaded = state.downloaded[post.id],
                        onOpen = { if (state.selecting) onToggleSelected(post) else onOpenPost(post) },
                        onDownload = { if (state.selecting) onToggleSelected(post) else pending = post },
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
    selecting: Boolean = false,
    selected: Boolean = false,
    /** Сколько скачано по видам по умолчанию; null — ничего не скачано и не списано. */
    downloaded: PostMark? = null,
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
            .then(if (selecting) Modifier.semantics { this.selected = selected } else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            /** Отметка сама не нажимается: касание по строке уже переключает её. */
            Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
        }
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
        downloaded?.let { mark ->
            /** Всё, что осталось, у источника удалено: скачивать нечего, но и скачанным не назовёшь. */
            val nothingToGet = mark.total == 0
            val main = when {
                nothingToGet -> stringResource(R.string.paw_post_all_unavailable, mark.unavailable)
                mark.complete -> stringResource(R.string.paw_post_downloaded)
                else -> stringResource(R.string.paw_post_partly_downloaded, mark.have, mark.total)
            }
            val note = if (!nothingToGet && mark.unavailable > 0) {
                stringResource(R.string.paw_post_unavailable_suffix, mark.unavailable)
            } else {
                ""
            }
            Text(
                text = main + note,
                style = MaterialTheme.typography.labelMedium,
                color = if (nothingToGet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 2.dp),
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

/** Уровень «пост»: поиск по заголовку и порядок, оба помнятся. */
@Composable
private fun PostsLevelHeader(
    ui: su.afk.kemonos.pawchive.levels.PawLevelUi,
    shown: Int,
    loaded: Int,
    onPick: (su.afk.kemonos.pawchive.levels.PawSortKey) -> Unit,
    onQuery: (String) -> Unit,
    onReset: () -> Unit,
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = ui.setting.query,
            onValueChange = onQuery,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.paw_posts_search_hint)) },
        )
        su.afk.kemonos.pawchive.levels.PawLevelRow(
            ui = ui,
            onPick = onPick,
            onApplyBelow = {},
            onReset = onReset,
        )
        if (ui.setting.isFiltered) {
            Text(
                text = stringResource(R.string.paw_posts_search_count, shown, loaded),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Asks before forgetting one creator's download records ([ForgetRecords]). */
@Composable
private fun ForgetDialog(step: ForgetRecords, creatorName: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val name = creatorName.ifBlank { stringResource(R.string.paw_untitled) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.paw_forget_title)) },
        text = {
            when (step) {
                ForgetRecords.Counting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 16.dp))
                    Text(stringResource(R.string.paw_forget_counting, name))
                }
                is ForgetRecords.Ready -> Text(
                    if (step.recorded == 0) stringResource(R.string.paw_forget_none, name, step.posts)
                    else stringResource(R.string.paw_forget_ready, name, step.posts, step.recorded),
                )
                is ForgetRecords.Failed -> Text(stringResource(R.string.paw_forget_failed, step.reason))
            }
        },
        confirmButton = {
            if (step is ForgetRecords.Ready && step.recorded > 0) {
                androidx.compose.material3.TextButton(onClick = onConfirm) { Text(stringResource(R.string.paw_forget_confirm)) }
            }
        },
        dismissButton = {
            val label = if (step is ForgetRecords.Ready && step.recorded > 0 || step is ForgetRecords.Counting) R.string.paw_forget_cancel else R.string.paw_forget_close
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(label)) }
        },
    )
}
