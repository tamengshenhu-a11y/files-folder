package su.afk.kemonos.main.route.topBar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import su.afk.kemonos.ui.R
import su.afk.kemonos.pikpak.api.BulkDownloadEntry
import su.afk.kemonos.pikpak.api.BulkDownloadPhase
import su.afk.kemonos.pikpak.api.BulkDownloadState
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.ui.imageLoader.AsyncImageWithStatus
import su.afk.kemonos.ui.uiUtils.format.buildCreatorAvatarUrl

/**
 * Полоса массовой загрузки над содержимым любого экрана.
 *
 * Живёт в Scaffold, а не внутри экрана автора: загрузка продолжается, пока
 * пользователь ходит по приложению, и её ход должен быть виден отовсюду.
 *
 * @param queued вся очередь; первый элемент — тот, что качается сейчас.
 * @param onStopAll снимает всё: и текущего автора, и заявки за ним.
 * @param onCancelReservation убирает одного автора из очереди.
 */
@Composable
internal fun BulkDownloadProgressBar(
    state: BulkDownloadState,
    queued: List<BulkDownloadEntry>,
    onStopAll: () -> Unit,
    onCancelReservation: (BulkDownloadEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    /** Скачок полосы на каждом файле выглядел бы дёрганым. */
    val fraction by animateFloatAsState(
        targetValue = state.fraction,
        label = "bulkDownloadProgress",
    )

    /**
     * Пока файлы не сосчитаны, вместо доли — что именно сейчас происходит.
     *
     * Сверка с облаком и чтение ленты у крупного автора идут минутами, и без
     * подписи полоса выглядела бы застрявшей.
     */
    val label = when (state.phase) {
        BulkDownloadPhase.CHECKING_CLOUD ->
            "${state.creatorName} · ${stringResource(R.string.bulk_download_phase_checking)}"

        BulkDownloadPhase.READING_FEED ->
            "${state.creatorName} · ${stringResource(R.string.bulk_download_phase_reading)}"

        BulkDownloadPhase.UNPACKING ->
            "${state.creatorName} · ${stringResource(R.string.bulk_download_phase_unpacking)}" +
                " (${state.pendingArchives})"

        BulkDownloadPhase.TRANSFERRING ->
            "${state.creatorName} · ${state.completedFiles}/${state.totalFiles} (${state.percent}%)"
    }

    /** В строке помещается пять аватаров; остальные видно только раскрыв очередь. */
    var expanded by remember { mutableStateOf(false) }
    var pendingCancel by remember { mutableStateOf<BulkDownloadEntry?>(null) }

    /**
     * Очередь опустела — держать раскрытым нечего.
     *
     * Через эффект, а не прямо в composition: запись состояния по ходу
     * отрисовки читается тем же кадром до самой записи, и панель успевала
     * нарисоваться пустой перед тем, как свернуться.
     */
    LaunchedEffect(queued.isEmpty()) {
        if (queued.isEmpty()) expanded = false
    }

    pendingCancel?.let { entry ->
        CancelReservationDialog(
            entry = entry,
            /** Первый в очереди — тот, что качается прямо сейчас. */
            isDownloading = queued.firstOrNull()?.key == entry.key,
            onConfirm = {
                onCancelReservation(entry)
                pendingCancel = null
            },
            onDismiss = { pendingCancel = null },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            /**
             * Заявки прижаты вправо и растут влево: последний добавленный
             * автор всегда оказывается с краю, а очередь читается по номерам.
             *
             * Нажатие на них раскрывает очередь целиком: пяти мест хватает
             * далеко не всегда, а до остальных иначе никак не добраться.
             */
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(enabled = queued.isNotEmpty()) { expanded = !expanded }
                    .padding(horizontal = 2.dp, vertical = 2.dp),
            ) {
                queued.take(MAX_SHOWN).forEachIndexed { index, entry ->
                    QueuedCreator(entry = entry, position = index + 1)
                }

                val hidden = queued.size - MAX_SHOWN
                if (hidden > 0) {
                    Text(
                        text = "+$hidden",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                }
            }

            /**
             * Остановка там же, где видно ход загрузки.
             *
             * Раньше она жила только на экране автора, а полоса видна отовсюду:
             * дойти до кнопки можно было, лишь вспомнив, кого именно качаешь.
             */
            IconButton(
                onClick = onStopAll,
                modifier = Modifier.size(STOP_BUTTON_SIZE),
            ) {
                Icon(
                    imageVector = Icons.Outlined.StopCircle,
                    contentDescription = stringResource(R.string.bulk_download_stop_all),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }

        val barModifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .padding(top = 4.dp)

        if (state.isIndeterminate) {
            LinearProgressIndicator(modifier = barModifier)
        } else {
            LinearProgressIndicator(progress = { fraction }, modifier = barModifier)
        }

        AnimatedVisibility(visible = expanded && queued.isNotEmpty()) {
            QueuedCreatorsPanel(
                queued = queued,
                onCreatorClick = { pendingCancel = it },
            )
        }
    }
}

/**
 * Вся очередь разом: по пять авторов в ряду, как и в свёрнутой строке.
 *
 * Высота ограничена и прокручивается: заявок бывает пара сотен, а панель
 * висит над содержимым экрана и не должна его вытеснять.
 */
@Composable
private fun QueuedCreatorsPanel(
    queued: List<BulkDownloadEntry>,
    onCreatorClick: (BulkDownloadEntry) -> Unit,
) {
    Column(modifier = Modifier.padding(top = 8.dp)) {
        HorizontalDivider()

        Text(
            text = stringResource(R.string.bulk_download_queue_title, queued.size),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
        )

        FlowRow(
            maxItemsInEachRow = MAX_SHOWN,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = PANEL_MAX_HEIGHT)
                .verticalScroll(rememberScrollState()),
        ) {
            queued.forEachIndexed { index, entry ->
                QueuedCreator(
                    entry = entry,
                    position = index + 1,
                    size = PANEL_AVATAR_SIZE,
                    onClick = { onCreatorClick(entry) },
                )
            }
        }
    }
}

/** Аватар автора с номером его места в очереди. */
@Composable
private fun QueuedCreator(
    entry: BulkDownloadEntry,
    position: Int,
    size: androidx.compose.ui.unit.Dp = AVATAR_SIZE,
    onClick: (() -> Unit)? = null,
) {
    val resolver = LocalDomainResolver.current

    val avatarUrl = remember(resolver, entry.service, entry.creatorId) {
        buildCreatorAvatarUrl(
            imageBaseUrl = resolver.creatorImageBaseUrlByService(entry.service),
            service = entry.service,
            creatorId = entry.creatorId,
            scheme = resolver.mediaUrlSchemeByService(entry.service),
        )
    }

    Box(
        contentAlignment = Alignment.BottomEnd,
        modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick),
    ) {
        AsyncImageWithStatus(
            model = avatarUrl,
            contentDescription = entry.creatorName,
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
        )

        Box(
            modifier = Modifier
                .size(BADGE_SIZE)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = position.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

/**
 * Подтверждение снятия заявки.
 *
 * Аватары стоят вплотную и мелкие: без вопроса промах убирал бы из очереди
 * не того автора, а вернуть его можно только заново найдя в списке.
 */
@Composable
private fun CancelReservationDialog(
    entry: BulkDownloadEntry,
    isDownloading: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.bulk_download_cancel_title)) },
        text = {
            Text(
                text = if (isDownloading) {
                    /** Из очереди он уйдёт, но уже начатую работу это не снимает. */
                    stringResource(R.string.bulk_download_cancel_running, entry.creatorName)
                } else {
                    stringResource(R.string.bulk_download_cancel_text, entry.creatorName)
                }
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.bulk_download_cancel_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.bulk_download_cancel_dismiss))
            }
        },
    )
}

private val STOP_BUTTON_SIZE = 32.dp
private val AVATAR_SIZE = 28.dp
private val PANEL_AVATAR_SIZE = 44.dp
private val PANEL_MAX_HEIGHT = 220.dp
private val BADGE_SIZE = 14.dp
private const val MAX_SHOWN = 5
