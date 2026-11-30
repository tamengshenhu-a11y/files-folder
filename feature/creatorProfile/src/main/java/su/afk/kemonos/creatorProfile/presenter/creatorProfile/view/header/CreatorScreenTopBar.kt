package su.afk.kemonos.creatorProfile.presenter.creatorProfile.view.header

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.domain.models.Profile
import su.afk.kemonos.preferences.ui.DateFormatMode
import su.afk.kemonos.ui.R
import su.afk.kemonos.ui.components.creator.header.CreatorHeader
import su.afk.kemonos.ui.date.toUiDateTime
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreatorScreenTopBar(
    profile: Profile?,
    dateFormatMode: DateFormatMode,
    platformUrl: String?,
    scrollBehavior: TopAppBarScrollBehavior?,
    onBack: () -> Unit,
    onToggleSearch: () -> Unit,
    onShare: () -> Unit,
    onOpenPlatform: (String) -> Unit,
    isInBlacklist: Boolean,
    onToggleBlacklist: () -> Unit,
    bulkDownloadInProgress: Boolean,
    downloadsActive: Boolean,
    onDownloadAllPosts: () -> Unit,
    onStopAllDownloads: () -> Unit,
    onAbortBulkDownload: () -> Unit,
    onAbortEverything: () -> Unit,
) {
    val extrasVisible by remember(scrollBehavior) {
        derivedStateOf {
            scrollBehavior?.state?.heightOffset?.let { it >= -1f } ?: true
        }
    }
    val isAtStartOfPage by remember(scrollBehavior) {
        derivedStateOf {
            scrollBehavior?.state?.let { appBarState ->
                abs(appBarState.heightOffset) < 0.5f &&
                        abs(appBarState.contentOffset) < 0.5f
            } ?: true
        }
    }

    Column {
        CreatorCenterBackTopBar(
            title = profile?.name.orEmpty(),
            showTitle = !isAtStartOfPage,
            onBack = onBack,
            scrollBehavior = scrollBehavior,
            actions = {
                if (profile == null) return@CreatorCenterBackTopBar
                CreatorTopBarActions(
                    profile = profile,
                    dateFormatMode = dateFormatMode,
                    platformUrl = platformUrl,
                    onToggleSearch = onToggleSearch,
                    onShare = onShare,
                    onOpenPlatform = onOpenPlatform,
                    isInBlacklist = isInBlacklist,
                    onToggleBlacklist = onToggleBlacklist,
                    bulkDownloadInProgress = bulkDownloadInProgress,
                    downloadsActive = downloadsActive,
                    onDownloadAllPosts = onDownloadAllPosts,
                    onStopAllDownloads = onStopAllDownloads,
                    onAbortBulkDownload = onAbortBulkDownload,
                    onAbortEverything = onAbortEverything,
                )
            }
        )

        AnimatedVisibility(visible = extrasVisible) {
            Column(modifier = Modifier.padding(horizontal = 8.dp)) {
                if (profile == null) return@AnimatedVisibility

                AnimatedVisibility(visible = isAtStartOfPage) {
                    CreatorHeader(
                        service = profile.service,
                        creatorId = profile.id,
                        creatorName = profile.name,
                    )
                }
            }
        }
    }
}

@Composable
private fun CreatorTopBarActions(
    profile: Profile,
    dateFormatMode: DateFormatMode,
    platformUrl: String?,
    onToggleSearch: () -> Unit,
    onShare: () -> Unit,
    onOpenPlatform: (String) -> Unit,
    isInBlacklist: Boolean,
    onToggleBlacklist: () -> Unit,
    bulkDownloadInProgress: Boolean,
    downloadsActive: Boolean,
    onDownloadAllPosts: () -> Unit,
    onStopAllDownloads: () -> Unit,
    onAbortBulkDownload: () -> Unit,
    onAbortEverything: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    IconButton(onClick = onToggleSearch) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = stringResource(R.string.search),
        )
    }

    IconButton(onClick = { expanded = true }) {
        Icon(
            imageVector = Icons.Default.MoreVert,
            contentDescription = null,
        )
    }

    CreatorTopBarMenu(
        expanded = expanded,
        updated = profile.updated,
        dateFormatMode = dateFormatMode,
        platformUrl = platformUrl,
        onDismiss = { expanded = false },
        onShare = {
            expanded = false
            onShare()
        },
        onOpenPlatform = { link ->
            expanded = false
            onOpenPlatform(link)
        },
        isInBlacklist = isInBlacklist,
        onToggleBlacklist = {
            expanded = false
            onToggleBlacklist()
        },
        bulkDownloadInProgress = bulkDownloadInProgress,
        downloadsActive = downloadsActive,
        onDownloadAllPosts = {
            expanded = false
            onDownloadAllPosts()
        },
        onStopAllDownloads = {
            expanded = false
            onStopAllDownloads()
        },
        onAbortBulkDownload = {
            expanded = false
            onAbortBulkDownload()
        },
        onAbortEverything = {
            expanded = false
            onAbortEverything()
        },
    )
}

@Composable
private fun CreatorTopBarMenu(
    expanded: Boolean,
    updated: String?,
    dateFormatMode: DateFormatMode,
    platformUrl: String?,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onOpenPlatform: (String) -> Unit,
    isInBlacklist: Boolean,
    onToggleBlacklist: () -> Unit,
    bulkDownloadInProgress: Boolean,
    downloadsActive: Boolean,
    onDownloadAllPosts: () -> Unit,
    onStopAllDownloads: () -> Unit,
    onAbortBulkDownload: () -> Unit,
    onAbortEverything: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.share)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null
                )
            },
            onClick = onShare
        )

        DropdownMenuItem(
            text = { Text(stringResource(R.string.download_all_posts)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null
                )
            },
            /** Пока идёт обход ленты, второй запуск только удвоит работу. */
            enabled = !bulkDownloadInProgress,
            onClick = onDownloadAllPosts
        )

        /**
         * Остановка показывается только когда есть что останавливать:
         * в покое это были бы два неработающих пункта в меню.
         */
        if (downloadsActive) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.download_all_posts_stop)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = null
                    )
                },
                onClick = onStopAllDownloads
            )
        }

        /** Жёсткий отказ доступен, пока хоть что-то идёт. */
        if (downloadsActive || bulkDownloadInProgress) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.download_all_posts_abort_everything)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = null
                    )
                },
                onClick = onAbortEverything
            )
        }

        if (bulkDownloadInProgress) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.download_all_posts_abort)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null
                    )
                },
                onClick = onAbortBulkDownload
            )
        }

        platformUrl?.let { link ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.open_platform_profile)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.OpenInBrowser,
                        contentDescription = null
                    )
                },
                onClick = { onOpenPlatform(link) }
            )
        }

        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (isInBlacklist) {
                            R.string.author_blacklist_remove_action
                        } else {
                            R.string.author_blacklist_add_action
                        }
                    )
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = null
                )
            },
            onClick = onToggleBlacklist
        )

        updated?.let { upd ->
            DropdownMenuItem(
                text = { Text(upd.toUiDateTime(dateFormatMode)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.DateRange,
                        contentDescription = null
                    )
                },
                enabled = false,
                onClick = {}
            )
        }
    }
}
