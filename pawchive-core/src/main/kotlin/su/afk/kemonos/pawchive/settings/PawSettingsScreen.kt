package su.afk.kemonos.pawchive.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.os.Build
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.labelRes
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import su.afk.kemonos.ui.presenter.baseScreen.CenterBackTopBar
import su.afk.kemonos.ui.scroll.rememberRememberedScrollState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PawSettingsScreen(
    state: PawSettingsState,
    onBack: () -> Unit,
    onConcurrency: (Int) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onFolderMode: (DownloadFolderMode) -> Unit,
    onRootFolder: (String) -> Unit,
    onSaveRoot: () -> Unit,
    onAddService: (Boolean) -> Unit,
    onToggleKind: (PawFileKind) -> Unit,
    onThumb: (ThumbSize) -> Unit,
    onCacheMb: (Int) -> Unit,
    onClearCache: () -> Unit,
    onDeleteArchive: (Boolean) -> Unit,
    onMoveExisting: () -> Unit,
    onRefreshStorage: () -> Unit,
    onStorageRoot: (Boolean) -> Unit = {},
    onClearLedger: () -> Unit = {},
    onClearUnavailable: () -> Unit = {},
    onOpenDriveAccounts: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onRefreshStorage()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Scaffold(
        topBar = {
            CenterBackTopBar(
                title = stringResource(R.string.paw_settings_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberRememberedScrollState("paw-settings"))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.paw_settings_downloads), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.paw_settings_concurrency),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..5).forEach { count ->
                    FilterChip(
                        selected = state.concurrency == count,
                        onClick = { onConcurrency(count) },
                        label = { Text(count.toString()) },
                    )
                }
            }
            Text(
                stringResource(R.string.paw_settings_concurrency_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SwitchRow(
                title = stringResource(R.string.paw_settings_wifi),
                checked = state.wifiOnly,
                onChecked = onWifiOnly,
            )

            val ownPlace = state.ownPlace
            if (ownPlace != null) {
                /** Сборка хранит загрузки у себя: папку в общей памяти выбирать и доступ давать не нужно. */
                Text(
                    ownPlace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                SwitchRow(
                    title = stringResource(R.string.paw_settings_storage_root),
                    checked = state.placeAtStorageRoot,
                    onChecked = onStorageRoot,
                )
                Text(
                    if (state.placeAtStorageRoot) stringResource(R.string.paw_settings_storage_root_hint, state.rootFolder)
                    else stringResource(R.string.paw_settings_location),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !state.canWriteShared) {
                    Button(onClick = {
                        PawStorage.manageAccessIntent(context)?.let { context.startActivity(it) }
                    }) { Text(stringResource(R.string.paw_settings_grant)) }
                }
                if (state.canWriteShared) {
                    Button(onClick = onMoveExisting) { Text(stringResource(R.string.paw_settings_move)) }
                }
            }
            SwitchRow(
                title = stringResource(R.string.paw_settings_delete_archive),
                checked = state.deleteArchive,
                onChecked = onDeleteArchive,
            )

            Text(stringResource(R.string.paw_settings_folder), style = MaterialTheme.typography.bodyMedium)
            DownloadFolderMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.folderMode == mode,
                    onClick = { onFolderMode(mode) },
                    label = { Text(stringResource(mode.labelRes())) },
                )
            }
            if (state.ownPlace == null) {
                OutlinedTextField(
                    value = state.rootFolder,
                    onValueChange = onRootFolder,
                    label = { Text(stringResource(R.string.paw_settings_root)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = onSaveRoot) { Text(stringResource(R.string.paw_save)) }
            }
            SwitchRow(
                title = stringResource(R.string.paw_settings_service_prefix),
                checked = state.addServiceName,
                onChecked = onAddService,
            )

            Text(stringResource(R.string.paw_settings_ledger, state.remembered), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.paw_settings_ledger_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onClearLedger, enabled = state.remembered > 0) {
                Text(stringResource(R.string.paw_settings_ledger_clear))
            }
            if (state.message == "ledger-cleared") {
                Text(stringResource(R.string.paw_settings_ledger_cleared), style = MaterialTheme.typography.bodySmall)
            }

            Text(stringResource(R.string.paw_settings_unavailable, state.unavailable), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.paw_settings_unavailable_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onClearUnavailable, enabled = state.unavailable > 0) {
                Text(stringResource(R.string.paw_settings_unavailable_clear))
            }
            if (state.message == "unavailable-cleared") {
                Text(stringResource(R.string.paw_settings_unavailable_cleared), style = MaterialTheme.typography.bodySmall)
            }

            Text(stringResource(R.string.paw_settings_default_kinds), style = MaterialTheme.typography.bodyMedium)
            state.kindChoices.forEach { kind ->
                SwitchRow(
                    title = stringResource(kind.labelRes()),
                    checked = kind in state.kinds,
                    onChecked = { onToggleKind(kind) },
                )
            }

            if (state.driveAccounts) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.paw_settings_drive_accounts), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.paw_settings_drive_accounts_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = onOpenDriveAccounts) { Text(stringResource(R.string.paw_settings_drive_accounts_open)) }
                }
            }

            HorizontalDivider()
            Text(stringResource(R.string.paw_settings_images), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThumbSize.entries.forEach { size ->
                    FilterChip(
                        selected = state.thumb == size,
                        onClick = { onThumb(size) },
                        label = { Text(stringResource(size.labelRes())) },
                    )
                }
            }
            Text(stringResource(R.string.paw_settings_cache), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(100, 300, 500).forEach { mb ->
                    FilterChip(
                        selected = state.cacheMb == mb,
                        onClick = { onCacheMb(mb) },
                        label = { Text("$mb MB") },
                    )
                }
            }
            Text(
                stringResource(R.string.paw_settings_cache_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onClearCache) { Text(stringResource(R.string.paw_settings_clear_cache)) }

            state.message?.let { message ->
                Text(
                    text = when {
                        message == "cleared" -> stringResource(R.string.paw_settings_cache_cleared)
                        message.startsWith("moved:") -> stringResource(
                            R.string.paw_settings_moved,
                            message.removePrefix("moved:").toIntOrNull() ?: 0,
                        )
                        else -> stringResource(R.string.paw_saved)
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

private fun DownloadFolderMode.labelRes(): Int = when (this) {
    DownloadFolderMode.CREATOR_POST_ID -> R.string.paw_folder_creator_post
    DownloadFolderMode.CREATOR_POST_TITLE_ID -> R.string.paw_folder_creator_title
    DownloadFolderMode.CREATOR -> R.string.paw_folder_creator
    DownloadFolderMode.SITE_CREATOR -> R.string.paw_folder_site_creator
    DownloadFolderMode.POST_ID -> R.string.paw_folder_post
    DownloadFolderMode.POST_TITLE_ID -> R.string.paw_folder_post_title
}

private fun ThumbSize.labelRes(): Int = when (this) {
    ThumbSize.SMALL -> R.string.paw_thumb_small
    ThumbSize.MEDIUM -> R.string.paw_thumb_medium
}
