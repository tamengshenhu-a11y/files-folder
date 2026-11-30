package su.afk.kemonos.pikpak.presenter

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pikpak.R
import su.afk.kemonos.pikpak.presenter.view.PikPakAccountCard
import su.afk.kemonos.pikpak.presenter.view.PikPakFailuresCard
import su.afk.kemonos.pikpak.presenter.view.PikPakPackedArchivesCard
import su.afk.kemonos.pikpak.presenter.view.PikPakSettingsSection
import su.afk.kemonos.pikpak.presenter.view.PikPakTransferItem
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.ui.presenter.baseScreen.BaseScreen
import su.afk.kemonos.ui.presenter.baseScreen.CenterBackTopBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PikPakScreen(
    state: PikPakState.State,
    onEvent: (PikPakState.Event) -> Unit,
) {
    /**
     * Кнопки решаются по счётчикам, а не по показанному окну.
     *
     * Экран держит последние несколько сотен задач, и провалившаяся могла
     * остаться за его пределами — кнопка повтора тогда просто не появлялась бы.
     */
    val hasFailed = (state.statusCounts[PikPakTransferStatus.FAILED] ?: 0) > 0
    val hasFinished = (state.statusCounts[PikPakTransferStatus.DONE] ?: 0) +
        (state.statusCounts[PikPakTransferStatus.CANCELED] ?: 0) > 0
    val hasActive = state.statusCounts
        .filterKeys { !it.isTerminal }
        .values.sum() > 0

    BaseScreen(
        isScroll = false,
        isLoading = state.isLoading,
        customTopBar = { scrollBehavior ->
            CenterBackTopBar(
                title = stringResource(R.string.pikpak_title),
                onBack = { onEvent(PikPakState.Event.BackClick) },
                scrollBehavior = scrollBehavior,
            ) {
                if (hasFailed) {
                    IconButton(onClick = { onEvent(PikPakState.Event.RetryAllFailed) }) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.pikpak_action_retry_all),
                        )
                    }
                }
                if (hasActive) {
                    IconButton(onClick = { onEvent(PikPakState.Event.CancelAllTransfers) }) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.pikpak_action_cancel_all),
                        )
                    }
                }
                if (hasFinished) {
                    IconButton(onClick = { onEvent(PikPakState.Event.RepairUnfinished) }) {
                        Icon(
                            imageVector = Icons.Outlined.CloudSync,
                            contentDescription = stringResource(R.string.pikpak_action_repair),
                        )
                    }
                }
                if (hasFinished) {
                    IconButton(onClick = { onEvent(PikPakState.Event.ClearFinished) }) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = stringResource(R.string.pikpak_action_clear_finished),
                        )
                    }
                }
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "account") {
                PikPakAccountCard(state = state, onEvent = onEvent)
            }

            item(key = "failures") {
                PikPakFailuresCard(
                    failures = state.failures,
                    onClear = { onEvent(PikPakState.Event.ClearFailures) },
                )
            }

            item(key = "packed_archives") {
                PikPakPackedArchivesCard(
                    archives = state.packedArchives,
                    onRetry = { onEvent(PikPakState.Event.RetryPackedArchives) },
                    onClear = { onEvent(PikPakState.Event.ClearPackedArchives) },
                )
            }

            item(key = "settings") {
                PikPakSettingsSection(state = state, onEvent = onEvent)
            }

            item(key = "filters") {
                TransferFilters(
                    selected = state.selectedFilter,
                    onSelect = { onEvent(PikPakState.Event.SelectFilter(it)) },
                )
            }

            val visible = state.visibleTransfers
            if (visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.pikpak_transfers_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            } else {
                items(items = visible, key = { it.id }) { item ->
                    PikPakTransferItem(item = item, onEvent = onEvent)
                }
            }
        }
    }
}

@Composable
private fun TransferFilters(
    selected: PikPakTransferFilter,
    onSelect: (PikPakTransferFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PikPakTransferFilter.entries.forEach { filter ->
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = { Text(stringResource(filter.labelRes())) },
            )
        }
    }
}

private fun PikPakTransferFilter.labelRes(): Int = when (this) {
    PikPakTransferFilter.ALL -> R.string.pikpak_filter_all
    PikPakTransferFilter.ACTIVE -> R.string.pikpak_filter_active
    PikPakTransferFilter.QUEUED -> R.string.pikpak_filter_queued
    PikPakTransferFilter.DONE -> R.string.pikpak_filter_done
    PikPakTransferFilter.FAILED -> R.string.pikpak_filter_failed
}
