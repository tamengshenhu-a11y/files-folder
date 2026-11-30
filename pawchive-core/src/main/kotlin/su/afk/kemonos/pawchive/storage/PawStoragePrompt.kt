package su.afk.kemonos.pawchive.storage

import android.os.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.pawchive.settings.PawSettingsStore

private enum class StorageAsk { None, Grant, Move }

/**
 * Один раз спрашивает доступ ко всем файлам и предлагает перенести уже
 * скачанное из Downloads. Отказ оставляет файлы на старом месте.
 */
@Composable
fun PawStoragePrompt(
    store: PawSettingsStore,
    rootName: suspend () -> String,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var ask by remember { mutableStateOf(StorageAsk.None) }
    var grantAsked by remember { mutableStateOf(false) }
    var pendingRoot by remember { mutableStateOf(PawSite.DOWNLOAD_ROOT) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            if (store.read().moveOffered || ask != StorageAsk.None) return@repeatOnLifecycle
            val root = rootName().ifBlank { PawSite.DOWNLOAD_ROOT }
            pendingRoot = root
            val needsGrant = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !PawStorage.canWriteSharedRoot()
            when {
                needsGrant && !grantAsked -> {
                    grantAsked = true
                    ask = StorageAsk.Grant
                }
                PawStorage.canWriteSharedRoot() && hasOldFiles(root) -> ask = StorageAsk.Move
                !needsGrant -> store.markMoveOffered()
            }
        }
    }

    when (ask) {
        StorageAsk.Grant -> AlertDialog(
            onDismissRequest = {
                store.markMoveOffered()
                ask = StorageAsk.None
            },
            title = { Text(stringResource(R.string.paw_storage_grant_title)) },
            text = { Text(stringResource(R.string.paw_storage_grant_body)) },
            confirmButton = {
                TextButton(onClick = {
                    PawStorage.manageAccessIntent(context)?.let { context.startActivity(it) }
                    ask = StorageAsk.None
                }) { Text(stringResource(R.string.paw_storage_grant_allow)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    store.markMoveOffered()
                    ask = StorageAsk.None
                }) { Text(stringResource(R.string.paw_storage_grant_later)) }
            },
        )
        StorageAsk.Move -> AlertDialog(
            onDismissRequest = {
                store.markMoveOffered()
                ask = StorageAsk.None
            },
            title = { Text(stringResource(R.string.paw_storage_move_title)) },
            text = { Text(stringResource(R.string.paw_storage_move_body)) },
            confirmButton = {
                TextButton(onClick = {
                    val root = pendingRoot
                    scope.launch(Dispatchers.IO) {
                        val atRoot = store.read().placeAtStorageRoot
                        PawStorage.moveExistingFromDownloads(root, atRoot)
                        if (root != PawSite.DOWNLOAD_ROOT) {
                            PawStorage.moveExistingFromDownloads(PawSite.DOWNLOAD_ROOT, atRoot)
                        }
                    }
                    store.markMoveOffered()
                    ask = StorageAsk.None
                }) { Text(stringResource(R.string.paw_storage_move_yes)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    store.markMoveOffered()
                    ask = StorageAsk.None
                }) { Text(stringResource(R.string.paw_storage_move_no)) }
            },
        )
        StorageAsk.None -> Unit
    }
}

private suspend fun hasOldFiles(rootName: String): Boolean = withContext(Dispatchers.IO) {
    listOf(rootName, PawSite.DOWNLOAD_ROOT).distinct().any { name ->
        val root = PawStorage.downloadsRoot(name)
        root.isDirectory && root.walkTopDown().any { it.isFile }
    }
}
