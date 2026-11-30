package su.afk.kemonos.pikpak.presenter.view

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pikpak.R
import su.afk.kemonos.storage.api.repository.pikpak.BulkFailure

/**
 * Посты, из которых не удалось забрать ни одного файла.
 *
 * Очередь переносов о них не знает — до неё они не дошли, — и раньше пропажа
 * была видна только тому, кто читает лог. Автор при этом выглядел выгруженным
 * целиком.
 */
@Composable
internal fun PikPakFailuresCard(
    failures: List<BulkFailure>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (failures.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }

    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(R.string.pikpak_failures_title, failures.size),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
            )

            Text(
                text = stringResource(R.string.pikpak_failures_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            if (expanded) {
                /** Раскрытый список ограничен: сотни строк здесь никто не читает. */
                failures.take(SHOWN).forEach { failure ->
                    Text(
                        text = "${failure.creatorName} · ${failure.postTitle}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                val hidden = failures.size - SHOWN
                if (hidden > 0) {
                    Text(
                        text = "+$hidden",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                TextButton(onClick = onClear) {
                    Text(text = stringResource(R.string.pikpak_failures_clear))
                }
            }
        }
    }
}

private const val SHOWN = 30
