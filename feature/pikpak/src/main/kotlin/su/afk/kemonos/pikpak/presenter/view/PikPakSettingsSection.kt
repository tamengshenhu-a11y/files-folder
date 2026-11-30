package su.afk.kemonos.pikpak.presenter.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pikpak.R
import su.afk.kemonos.pikpak.presenter.PikPakState

@Composable
internal fun PikPakSettingsSection(
    state: PikPakState.State,
    onEvent: (PikPakState.Event) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.pikpak_settings_title),
                style = MaterialTheme.typography.titleMedium,
            )

            PikPakSwitchRow(
                title = stringResource(R.string.pikpak_setting_enabled_title),
                subtitle = stringResource(R.string.pikpak_setting_enabled_subtitle),
                checked = state.settings.enabled,
                /** Без аккаунта включать нечего: перенос всё равно не стартует. */
                enabled = state.account != null,
                onCheckedChange = { onEvent(PikPakState.Event.ToggleEnabled(it)) },
            )

            PikPakSwitchRow(
                title = stringResource(R.string.pikpak_setting_keep_local_title),
                subtitle = stringResource(R.string.pikpak_setting_keep_local_subtitle),
                checked = state.settings.keepLocalCopy,
                onCheckedChange = { onEvent(PikPakState.Event.ToggleKeepLocalCopy(it)) },
            )

            PikPakSwitchRow(
                title = stringResource(R.string.pikpak_setting_wifi_only_title),
                subtitle = stringResource(R.string.pikpak_setting_wifi_only_subtitle),
                checked = state.settings.wifiOnly,
                onCheckedChange = { onEvent(PikPakState.Event.ToggleWifiOnly(it)) },
            )

            PikPakSwitchRow(
                title = stringResource(R.string.pikpak_setting_group_by_creator_title),
                subtitle = stringResource(R.string.pikpak_setting_group_by_creator_subtitle),
                checked = state.settings.groupByCreator,
                onCheckedChange = { onEvent(PikPakState.Event.ToggleGroupByCreator(it)) },
            )

            PikPakSwitchRow(
                title = stringResource(R.string.pikpak_setting_local_only_title),
                subtitle = stringResource(R.string.pikpak_setting_local_only_subtitle),
                checked = state.settings.localOnly,
                onCheckedChange = { onEvent(PikPakState.Event.ToggleLocalOnly(it)) },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.inputRemoteRoot,
                    onValueChange = { onEvent(PikPakState.Event.InputRemoteRootChanged(it)) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.pikpak_setting_remote_root_label)) },
                )
                TextButton(onClick = { onEvent(PikPakState.Event.SaveRemoteRoot) }) {
                    Text(stringResource(R.string.pikpak_setting_remote_root_save))
                }
            }
        }
    }
}

@Composable
private fun PikPakSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
    HorizontalDivider()
}
