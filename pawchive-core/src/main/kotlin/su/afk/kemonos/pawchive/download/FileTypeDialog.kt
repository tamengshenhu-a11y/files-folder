package su.afk.kemonos.pawchive.download

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pawchive.R

/**
 * Выбор типов файлов перед загрузкой.
 *
 * По умолчанию отмечено всё: так одиночный пост забирается целиком, а снять
 * лишнее можно до старта. Пустой набор кнопку не включает. Google Drive —
 * отдельной строкой ниже: это не тип файла, а ссылки в тексте поста.
 *
 * @param choices что предложить; Drive в нём есть только там, где его качают.
 */
@Composable
internal fun FileTypeDialog(
    title: String,
    initial: Set<PawFileKind> = PawFileKind.ALL,
    choices: List<PawFileKind> = PawFileKind.choices(driveSupported = false),
    onConfirm: (Set<PawFileKind>) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(initial, choices) {
        mutableStateOf(initial.filter { it in choices }.toSet().ifEmpty { choices.toSet() })
    }
    val types = choices.filter { it != PawFileKind.DRIVE }
    val toggle = { kind: PawFileKind -> selected = if (kind in selected) selected - kind else selected + kind }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.paw_download_kinds))
                types.forEach { kind -> KindRow(kind, checked = kind in selected, onToggle = { toggle(kind) }) }
                if (PawFileKind.DRIVE in choices) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    KindRow(PawFileKind.DRIVE, checked = PawFileKind.DRIVE in selected, onToggle = { toggle(PawFileKind.DRIVE) })
                    Text(
                        text = stringResource(R.string.paw_kind_drive_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 48.dp),
                    )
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

@Composable
private fun KindRow(kind: PawFileKind, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Text(stringResource(kind.labelRes()))
    }
}

internal fun PawFileKind.labelRes(): Int = when (this) {
    PawFileKind.IMAGE -> R.string.paw_kind_image
    PawFileKind.VIDEO -> R.string.paw_kind_video
    PawFileKind.GIF -> R.string.paw_kind_gif
    PawFileKind.ZIP -> R.string.paw_kind_zip
    PawFileKind.RAR -> R.string.paw_kind_rar
    PawFileKind.SEVEN_Z -> R.string.paw_kind_7z
    PawFileKind.DRIVE -> R.string.paw_kind_drive
}
