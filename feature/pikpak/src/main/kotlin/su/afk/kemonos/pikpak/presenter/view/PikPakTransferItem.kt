package su.afk.kemonos.pikpak.presenter.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pikpak.R
import su.afk.kemonos.pikpak.presenter.PikPakState
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.ui.uiUtils.size.formatBytes

@Composable
internal fun PikPakTransferItem(
    item: PikPakTransfer,
    onEvent: (PikPakState.Event) -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.remotePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                TransferActions(item = item, onEvent = onEvent)
            }

            Text(
                text = item.statusLine(),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.status == PikPakTransferStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            if (item.status.isRunning) {
                val total = item.sizeBytes
                if (total > 0L) {
                    LinearProgressIndicator(
                        progress = { (item.progressBytes.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    /** Размер неизвестен, пока не пришёл Content-Length. */
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun TransferActions(
    item: PikPakTransfer,
    onEvent: (PikPakState.Event) -> Unit,
) {
    Row {
        when {
            item.status.isRunning || item.status == PikPakTransferStatus.QUEUED ->
                IconButton(onClick = { onEvent(PikPakState.Event.CancelTransfer(item.id)) }) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.pikpak_action_cancel),
                    )
                }

            item.status == PikPakTransferStatus.FAILED ||
                    item.status == PikPakTransferStatus.CANCELED ->
                IconButton(onClick = { onEvent(PikPakState.Event.RetryTransfer(item.id)) }) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.pikpak_action_retry),
                    )
                }
        }

        IconButton(onClick = { onEvent(PikPakState.Event.DeleteTransfer(item.id)) }) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = stringResource(R.string.pikpak_action_delete),
            )
        }
    }
}

@Composable
private fun PikPakTransfer.statusLine(): String {
    val statusText = stringResource(status.labelRes())

    return when {
        status == PikPakTransferStatus.FAILED && !errorMessage.isNullOrBlank() ->
            "$statusText · $errorMessage"

        status == PikPakTransferStatus.DONE && instantUpload ->
            "$statusText · " + stringResource(R.string.pikpak_status_instant)

        sizeBytes > 0L && status.isRunning ->
            "$statusText · ${formatBytes(progressBytes)} / ${formatBytes(sizeBytes)}"

        sizeBytes > 0L -> "$statusText · ${formatBytes(sizeBytes)}"

        else -> statusText
    }
}

private fun PikPakTransferStatus.labelRes(): Int = when (this) {
    PikPakTransferStatus.QUEUED -> R.string.pikpak_status_queued
    PikPakTransferStatus.DOWNLOADING -> R.string.pikpak_status_downloading
    PikPakTransferStatus.DOWNLOADED -> R.string.pikpak_status_downloaded
    PikPakTransferStatus.UPLOADING -> R.string.pikpak_status_uploading
    PikPakTransferStatus.DONE -> R.string.pikpak_status_done
    PikPakTransferStatus.FAILED -> R.string.pikpak_status_failed
    PikPakTransferStatus.CANCELED -> R.string.pikpak_status_canceled
}
