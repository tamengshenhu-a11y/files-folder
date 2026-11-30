package su.afk.kemonos.pikpak.presenter.view

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import su.afk.kemonos.storage.api.repository.pikpak.PostArchive

/**
 * Архивы, уехавшие в облако запакованными.
 *
 * Такой пост считается выгруженным — архив-то на месте, — и следующий обход
 * его пропускает. Без этого списка о них нельзя было бы даже узнать.
 */
@Composable
internal fun PikPakPackedArchivesCard(
    archives: List<PostArchive>,
    onRetry: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (archives.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }

    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(R.string.pikpak_packed_title, archives.size),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
            )

            Text(
                text = stringResource(R.string.pikpak_packed_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            if (expanded) {
                /** Раскрытый список ограничен: сотни строк здесь никто не читает. */
                archives.take(SHOWN).forEach { archive ->
                    Text(
                        text = "${archive.creatorName} · ${archive.postTitle}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )

                    /**
                     * Ноль перебранных паролей — это не «пароль не подошёл», а
                     * «пароля нигде не было»: поломки разные, и чинятся разно.
                     */
                    Text(
                        text = stringResource(
                            R.string.pikpak_packed_entry,
                            archive.archiveName,
                            archive.candidates,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val hidden = archives.size - SHOWN
                if (hidden > 0) {
                    Text(
                        text = "+$hidden",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                Row {
                    TextButton(onClick = onRetry) {
                        Text(text = stringResource(R.string.pikpak_packed_retry))
                    }

                    TextButton(onClick = onClear) {
                        Text(text = stringResource(R.string.pikpak_packed_clear))
                    }
                }
            }
        }
    }
}

private const val SHOWN = 20
