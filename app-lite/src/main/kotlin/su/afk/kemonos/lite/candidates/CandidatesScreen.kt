package su.afk.kemonos.lite.candidates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Файлы автора: отбор по виду и выбор поштучно или пачкой.
 *
 * Вид — не украшение, а способ забрать «только архивы» или «только видео», не
 * разбирая руками сотни строк.
 */
@Composable
internal fun CandidatesScreen(
    state: CandidatesState,
    onToggleKind: (CandidateKind) -> Unit,
    onToggle: (DownloadCandidate) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onDownload: () -> Unit,
    onStop: () -> Unit,
    onOpenPost: (DownloadCandidate) -> Unit,
    onRetry: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {

        if (state.loading) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
            }
            return@Column
        }

        state.error?.let { message ->
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onRetry) { Text("Retry") }
            }
            return@Column
        }

        val counts = state.counts

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            CandidateKind.entries.forEach { kind ->
                val count = counts[kind] ?: 0
                if (count == 0) return@forEach

                FilterChip(
                    selected = kind in state.kinds,
                    onClick = { onToggleKind(kind) },
                    label = { Text(kind.label() + " (" + count + ")") },
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = state.selected.size.toString() + " / " + state.visible.size,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSelectAllVisible) { Text("Select shown") }
            TextButton(onClick = onClearSelection) { Text("Clear") }
        }

        HorizontalDivider()

        /**
         * Файлы сгруппированы по постам, а заголовок поста открывает сам пост.
         *
         * Плоский список не говорил, откуда файл взялся: имена у авторов
         * повторяются из поста в пост, и выбирать приходилось вслепую.
         */
        LazyColumn(modifier = Modifier.weight(1f)) {
            state.visibleByPost.forEach { group ->
                item(key = "post:" + group.postId) {
                    ListItem(
                        headlineContent = {
                            Text(
                                text = group.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        },
                        supportingContent = {
                            Text(
                                text = group.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPost(group.files.first()) },
                    )
                }

                items(group.files, key = { it.url }) { candidate ->
                    ListItem(
                        headlineContent = {
                            Text(
                                text = candidate.fileName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = { Text(text = candidate.kind.label()) },
                        leadingContent = {
                            Checkbox(
                                checked = candidate.url in state.selected,
                                onCheckedChange = { onToggle(candidate) },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        HorizontalDivider()

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            Text(
                text = when {
                    state.stopped -> "Stopped"
                    state.queued > 0 -> "queued " + state.queued
                    else -> ""
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (state.stopped) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.weight(1f),
            )

            /** Остановка видна, пока есть что останавливать. */
            if (state.sending && !state.stopped) {
                OutlinedButton(onClick = onStop) { Text("Stop") }
            }

            Button(
                onClick = onDownload,
                enabled = state.selected.isNotEmpty(),
            ) {
                Text(if (state.stopped) "Resume " + state.selected.size else "Download " + state.selected.size)
            }
        }
    }
}

private fun CandidateKind.label(): String = when (this) {
    CandidateKind.IMAGE -> "Image"
    CandidateKind.VIDEO -> "Video"
    CandidateKind.GIF -> "GIF"
    CandidateKind.ZIP -> "ZIP"
    CandidateKind.RAR -> "RAR"
    CandidateKind.OTHER -> "Other"
}
