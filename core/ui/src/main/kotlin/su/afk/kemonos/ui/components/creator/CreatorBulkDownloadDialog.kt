package su.afk.kemonos.ui.components.creator

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.ui.R

/**
 * Подтверждение массовой загрузки, начатой долгим нажатием на авторе.
 *
 * Спрашивать обязательно: жест лёгкий, а последствие — обход всей ленты
 * автора, и случайно задетый список стоил бы гигабайтов трафика.
 *
 * @param onConfirmFromScratch начать, не доверяя записям о выгруженном.
 */
@Composable
fun CreatorBulkDownloadDialog(
    creatorName: String,
    onConfirm: () -> Unit,
    onConfirmFromScratch: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.bulk_download_long_press_title)) },
        text = {
            Column {
                Text(text = stringResource(R.string.bulk_download_long_press_text, creatorName))

                /**
                 * Второй способ начать нужен авторам, чьи архивы остались
                 * запакованными раньше, чем за исходами распаковки начали
                 * следить: их посты записаны выгруженными, и обычный запуск до
                 * них не доберётся — пропустит по записям, ничего не проверив.
                 */
                TextButton(
                    onClick = onConfirmFromScratch,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Text(text = stringResource(R.string.bulk_download_from_scratch))
                }

                Text(
                    text = stringResource(R.string.bulk_download_from_scratch_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.bulk_download_long_press_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.bulk_download_long_press_cancel))
            }
        },
    )
}
