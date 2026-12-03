package su.afk.kemonos.pawchive.levels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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

/** Что экрану нужно, чтобы показать свой уровень. */
data class PawLevelUi(
    val level: PawLevel,
    val label: String,
    val setting: PawLevelSetting,
    /** Имена уровней ниже, для пункта «применить ниже»; пусто — ниже ничего нет. */
    val lowerLabels: List<String>,
)

/**
 * Строка уровня: его имя (с меню «применить ко всем ниже» и «как было») и
 * ключи сортировки. Повторное касание ключа меняет направление.
 */
@Composable
fun PawLevelRow(
    ui: PawLevelUi,
    onPick: (PawSortKey) -> Unit,
    onApplyBelow: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            AssistChip(
                onClick = { menu = true },
                label = { Text(stringResource(R.string.paw_level_chip, ui.label)) },
                leadingIcon = { Icon(Icons.Default.Layers, contentDescription = null) },
                trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (ui.lowerLabels.isNotEmpty()) {
                    DropdownMenuItem(
                        text = {
                            Text(stringResource(R.string.paw_level_apply_below, ui.label, ui.lowerLabels.joinToString("・")))
                        },
                        onClick = {
                            onApplyBelow()
                            menu = false
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.paw_level_reset, ui.label)) },
                    onClick = {
                        onReset()
                        menu = false
                    },
                )
            }
        }
        PawLevelSetting.keysOf(ui.level).forEach { key ->
            val on = ui.setting.key == key
            FilterChip(
                selected = on,
                onClick = { onPick(key) },
                label = {
                    val arrow = if (!on) "" else if (ui.setting.ascending) " ↑" else " ↓"
                    Text(stringResource(key.labelRes(ui.level)) + arrow)
                },
            )
        }
    }
}

private fun PawSortKey.labelRes(level: PawLevel): Int = when (this) {
    PawSortKey.NAME -> if (level == PawLevel.POST) R.string.paw_level_key_title else R.string.paw_level_key_name
    PawSortKey.ADDED -> if (level == PawLevel.POST) R.string.paw_level_key_published else R.string.paw_level_key_updated
    PawSortKey.FAVORITED -> R.string.paw_level_key_favorited
}
