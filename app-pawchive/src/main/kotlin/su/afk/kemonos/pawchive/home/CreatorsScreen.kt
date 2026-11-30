package su.afk.kemonos.pawchive.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.download.FileTypeDialog
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.ui.PawRemoteImage
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.ui.presenter.baseScreen.CenterBackTopBar
import su.afk.kemonos.ui.uiUtils.format.buildCreatorAvatarUrl

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun CreatorsScreen(
    state: CreatorsState,
    onRefresh: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenCreator: (FavoriteArtist) -> Unit,
    onDownloadCreator: (FavoriteArtist, Set<PawFileKind>) -> Unit,
    onSort: (CreatorSort) -> Unit,
) {
    var pending by remember { mutableStateOf<FavoriteArtist?>(null) }

    pending?.let { creator ->
        FileTypeDialog(
            title = stringResource(R.string.paw_download_title_creator),
            initial = state.defaultKinds,
            onConfirm = { kinds ->
                onDownloadCreator(creator, kinds)
                pending = null
            },
            onDismiss = { pending = null },
        )
    }

    Scaffold(
        topBar = {
            CenterBackTopBar(
                title = stringResource(R.string.paw_creators_title),
                onBack = {},
                showBack = false,
            )
        },
    ) { padding ->
        when {
            !state.signedIn -> SignedOut(
                modifier = Modifier.padding(padding),
                onOpenAccount = onOpenAccount,
            )

            state.loading && state.creators.isEmpty() -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            else -> {
                var scrubFraction by remember { mutableFloatStateOf(0f) }
                var scrubbing by remember { mutableStateOf(false) }
                val indexed = remember(state.creators) {
                    state.creators.associate { creator ->
                        "${creator.service}:${creator.id}" to indexLetter(creator.name.ifBlank { creator.id })
                    }
                }
                val scrubLetter = if (scrubbing) indexLetterAt(scrubFraction) else null
                val visible = if (scrubLetter == null) {
                    state.creators
                } else {
                    state.creators.filter { indexed["${it.service}:${it.id}"] == scrubLetter }
                }
                val density = LocalDensity.current
                val exclusionHeight = with(density) { 200.dp.toPx() }
                val edgePx = with(density) { 24.dp.toPx() }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .systemGestureExclusion { coordinates ->
                            val height = coordinates.size.height.toFloat()
                            val top = ((height - exclusionHeight) / 2f).coerceAtLeast(0f)
                            Rect(
                                left = 0f,
                                top = top,
                                right = edgePx,
                                bottom = (top + exclusionHeight).coerceAtMost(height),
                            )
                        }
                        .creatorEdgeScrub(
                            onScrub = { fraction ->
                                scrubFraction = fraction
                                scrubbing = true
                            },
                            onEnd = { scrubbing = false },
                        ),
                ) {
                PullToRefreshBox(
                modifier = Modifier.fillMaxSize(),
                isRefreshing = state.loading,
                onRefresh = onRefresh,
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    if (scrubLetter == null) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(
                                text = stringResource(R.string.paw_creators_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SortMenu(selected = state.sort, onSort = onSort)
                        }
                    }
                    } else {
                        item {
                            Text(
                                text = scrubLetter.toString(),
                                style = MaterialTheme.typography.headlineSmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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

                    if (state.message != null) {
                        item {
                            Text(
                                text = stringResource(R.string.paw_download_started),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    if (visible.isEmpty() && state.error == null && !state.loading) {
                        item {
                            Text(
                                text = stringResource(
                                    if (scrubLetter == null) R.string.paw_creators_empty else R.string.paw_index_empty,
                                ),
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }

                    items(visible, key = { "${it.service}:${it.id}" }) { creator ->
                        CreatorRow(
                            creator = creator,
                            onOpen = { onOpenCreator(creator) },
                            onDownload = { pending = creator },
                        )
                        HorizontalDivider()
                    }
                }
            }
                if (scrubLetter != null) {
                    CreatorIndexRail(letter = scrubLetter, fraction = scrubFraction)
                }
                }
            }
        }
    }
}

@Composable
private fun SignedOut(modifier: Modifier, onOpenAccount: () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.paw_creators_signed_out))
        Button(onClick = onOpenAccount) {
            Text(stringResource(R.string.paw_sign_in))
        }
    }
}

@Composable
private fun SortMenu(selected: CreatorSort, onSort: (CreatorSort) -> Unit) {
    var open by remember { mutableStateOf(false) }

    Box {
        TextButton(onClick = { open = true }) {
            Text(stringResource(R.string.paw_sort) + ": " + stringResource(selected.labelRes()))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            CreatorSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.labelRes())) },
                    onClick = {
                        onSort(option)
                        open = false
                    },
                )
            }
        }
    }
}

private fun CreatorSort.labelRes(): Int = when (this) {
    CreatorSort.UPDATED_NEWEST -> R.string.paw_sort_updated_newest
    CreatorSort.UPDATED_OLDEST -> R.string.paw_sort_updated_oldest
    CreatorSort.FAVORITED_NEWEST -> R.string.paw_sort_favorited_newest
    CreatorSort.FAVORITED_OLDEST -> R.string.paw_sort_favorited_oldest
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CreatorRow(
    creator: FavoriteArtist,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
) {
    val resolver = LocalDomainResolver.current
    val iconUrl = remember(resolver, creator.service, creator.id) {
        buildCreatorAvatarUrl(
            imageBaseUrl = resolver.creatorImageBaseUrlByService(creator.service),
            service = creator.service,
            creatorId = creator.id,
            scheme = resolver.mediaUrlSchemeByService(creator.service),
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onDownload)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PawRemoteImage(
            url = iconUrl,
            contentDescription = stringResource(R.string.paw_creator_icon),
            placeholder = Icons.Outlined.Person,
            decodePx = 168,
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(text = creator.name.ifBlank { creator.id }, style = MaterialTheme.typography.titleMedium)
            Text(
                text = creator.service + creator.updated.take(10).let { date ->
                    if (date.isBlank()) "" else " · $date"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
