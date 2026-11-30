package su.afk.kemonos.creatorProfile.presenter.creatorProfile.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.domain.models.Tag
import su.afk.kemonos.ui.R

/**
 * Вопрос перед массовой загрузкой: как раскладывать архивы и что брать.
 *
 * Раскладка спрашивается один раз на запуск, а не на каждый пост: смешанная
 * раскладка в папке одного автора не нужна никому.
 *
 * Метки — способ взять у автора только часть. Ничего не выбрано значит «весь
 * автор», как и было: отбор включается только явным выбором.
 */
@Composable
internal fun BulkDownloadDialog(
    initialFlat: Boolean,
    tags: List<Tag>,
    onConfirm: (zipFlat: Boolean, tags: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var flat by remember(initialFlat) { mutableStateOf(initialFlat) }

    /** Выбор живёт столько же, сколько диалог: закрыли — забыли. */
    val picked = remember { mutableStateMapOf<String, Unit>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bulk_download_zip_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.bulk_download_zip_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                ZipLayoutOption(
                    label = stringResource(R.string.bulk_download_zip_flat),
                    selected = flat,
                    onSelect = { flat = true },
                )
                ZipLayoutOption(
                    label = stringResource(R.string.bulk_download_zip_folders),
                    selected = !flat,
                    onSelect = { flat = false },
                )

                if (tags.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Text(
                        text = stringResource(R.string.bulk_download_tags_title),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(R.string.bulk_download_tags_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = TAGS_MAX_HEIGHT)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        tags.forEach { tag ->
                            FilterChip(
                                selected = tag.tag in picked,
                                onClick = {
                                    if (tag.tag in picked) picked.remove(tag.tag)
                                    else picked[tag.tag] = Unit
                                },
                                label = { Text("#" + tag.tag + " (" + tag.postCount + ")") },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(flat, picked.keys.toList()) }) {
                Text(
                    text = if (picked.isEmpty()) {
                        stringResource(R.string.download_all_posts)
                    } else {
                        stringResource(R.string.bulk_download_tags_confirm, picked.size)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        },
    )
}

@Composable
private fun ZipLayoutOption(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Меток у автора бывают сотни: список прокручивается, диалог не растёт. */
private val TAGS_MAX_HEIGHT = 180.dp
