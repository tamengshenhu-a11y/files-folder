package su.afk.kemonos.pawchive.download

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import su.afk.kemonos.pawchive.R

/**
 * Выбор типов файлов перед загрузкой.
 *
 * По умолчанию отмечено всё: так одиночный пост забирается целиком, а снять
 * лишнее можно до старта. Пустой набор кнопку не включает.
 */
@Composable
internal fun FileTypeDialog(
    title: String,
    initial: Set<PawFileKind> = PawFileKind.ALL,
    onConfirm: (Set<PawFileKind>) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(initial) { mutableStateOf(initial.ifEmpty { PawFileKind.ALL }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.paw_download_kinds))
                PawFileKind.entries.forEach { kind ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selected = if (kind in selected) selected - kind else selected + kind
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = kind in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + kind else selected - kind
                            },
                        )
                        Text(stringResource(kind.labelRes()))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selected) },
                enabled = selected.isNotEmpty(),
            ) {
                Text(stringResource(R.string.paw_download_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.paw_download_cancel))
            }
        },
    )
}

internal fun PawFileKind.labelRes(): Int = when (this) {
    PawFileKind.IMAGE -> R.string.paw_kind_image
    PawFileKind.VIDEO -> R.string.paw_kind_video
    PawFileKind.GIF -> R.string.paw_kind_gif
    PawFileKind.ZIP -> R.string.paw_kind_zip
    PawFileKind.RAR -> R.string.paw_kind_rar
    PawFileKind.SEVEN_Z -> R.string.paw_kind_7z
}
