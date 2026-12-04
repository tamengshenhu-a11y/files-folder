package su.afk.kemonos.vault.shell

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import su.afk.kemonos.vault.ui.Numeric
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import su.afk.kemonos.pawchive.download.PawDownloadActivity
import su.afk.kemonos.pawchive.download.PawDownloadStopper
import su.afk.kemonos.pawchive.download.PawSweeper
import javax.inject.Inject

@HiltViewModel
class DownloadControlViewModel @Inject constructor(
    private val stopper: PawDownloadStopper,
    private val sweeper: PawSweeper,
    opener: su.afk.kemonos.vault.di.AppFolderOpener,
    drivePending: su.afk.kemonos.pawchive.drive.DrivePendingStore,
) : ViewModel() {

    /** Drive links waiting for a Google account: shown as a bar that opens the question. */
    val driveWaiting: StateFlow<Int> = drivePending.items
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Folders tapped in the progress list, to be shown in Browse. */
    val folderRequests = opener.requests

    /** The Download menu came on screen: finished files left in staging go to the outbox. */
    fun onResume() {
        viewModelScope.launch { withContext(Dispatchers.IO) { sweeper.sweepIfIdle(lookInDownloader = true) } }
    }

    /**
     * One look for the bar and for the sweep below: two collectors of the
     * plain flow asked the downloaders twice as often.
     */
    val activity: StateFlow<PawDownloadActivity> = stopper.activity
        .stateIn(viewModelScope, SharingStarted.Eagerly, PawDownloadActivity(0, 0))

    init {
        /**
         * Downloads restarted from the progress list finish without a worker
         * waiting for them. Each time the number of running downloads drops,
         * finished files are moved from the private staging folder to the save
         * folder (and unpacked), so none stay hidden there. While a queue runs
         * it moves its own files, with its posts' texts for archive passwords,
         * so this waits for it ([PawSweeper.sweepIfIdle]).
         */
        viewModelScope.launch {
            var last = Int.MAX_VALUE
            activity.collect { now ->
                if (now.downloading < last) withContext(Dispatchers.IO) { sweeper.sweepIfIdle() }
                last = now.downloading
            }
        }
    }

    private val _stopping = MutableStateFlow(false)
    val stopping: StateFlow<Boolean> = _stopping.asStateFlow()

    fun stopEverything() {
        if (_stopping.value) return
        _stopping.value = true
        viewModelScope.launch {
            try {
                stopper.stopEverything()
            } finally {
                _stopping.value = false
            }
        }
    }
}

/**
 * Where finished downloads go: encrypted to Google Drive. Shown while files
 * wait in the private outbox, or when the vault is not open yet.
 */
@Composable
fun VaultUploadBar(status: su.afk.kemonos.vault.store.VaultStatus, upload: su.afk.kemonos.vault.store.UploadProgress, onOpen: () -> Unit) {
    val ready = status is su.afk.kemonos.vault.store.VaultStatus.Ready
    if (ready && upload.waitingFiles == 0 && upload.current == null) return
    Surface(color = if (ready) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    !ready -> "保管庫が開かれていません。ダウンロードしたファイルは端末内の非公開領域で待ち、保管庫を開くと暗号化して Google ドライブへ送ります（${upload.waitingFiles} 件待機中）。"
                    upload.current != null && upload.total > 0 ->
                        "暗号化して送信中 ${upload.active} 件 ${upload.sent * 100 / upload.total}%" +
                            (if (upload.speed > 0) "  ${su.afk.kemonos.vault.ui.formatSize(upload.speed)}/秒" else "") +
                            "  ・ 待機 ${upload.waitingFiles} 件"
                    else -> "送信待ち ${upload.waitingFiles} 件" + (upload.problem?.let { "（$it）" } ?: "")
                },
                style = MaterialTheme.typography.bodySmall.merge(Numeric),
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            TextButton(onClick = onOpen) { Text(if (ready) "詳細" else "開く") }
        }
    }
}

/**
 * Shown above the Download screens while anything is going on: posts still
 * being looked through, or files at the system downloader. One button stops
 * both, so nothing keeps queueing behind the user's back.
 */
@Composable
fun DownloadActivityBar(activity: PawDownloadActivity, stopping: Boolean, onStop: () -> Unit) {
    if (!activity.busy && !stopping) return
    var confirm by remember { mutableStateOf(false) }

    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    stopping -> "止めています…"
                    activity.scanning > 0 && activity.downloading > 0 ->
                        "投稿を確認中 ${activity.scanning} 件、ダウンロード中 ${activity.downloading} 件"
                    activity.scanning > 0 -> "投稿を確認して順番待ちに入れています（${activity.scanning} 件）"
                    else -> "ダウンロード中 ${activity.downloading} 件"
                },
                style = MaterialTheme.typography.bodyMedium.merge(Numeric),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Button(
                onClick = { confirm = true },
                enabled = !stopping,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                Text("すべて停止")
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("ダウンロードをすべて止めますか") },
            text = {
                Text(
                    "投稿の確認と順番待ちへの追加をやめ、ダウンロード中・待機中のファイルもすべて止めます。" +
                        "止めたファイルは「進行状況」の「すべてやり直す」で再開できます。" +
                        "作者や投稿をもう一度ダウンロードすると、済んだファイルを飛ばして続きから始まります。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onStop()
                }) { Text("すべて停止") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("続ける") } },
        )
    }
}

/** Drive links that open only with a Google account wait for the person's answer. */
@Composable
fun DriveWaitingBar(count: Int, onOpen: () -> Unit) {
    if (count <= 0) return
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Google アカウントが必要なドライブのリンクが $count 件あります。",
                style = MaterialTheme.typography.bodySmall.merge(Numeric),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            TextButton(
                onClick = onOpen,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
            ) { Text("確認する") }
        }
    }
}
