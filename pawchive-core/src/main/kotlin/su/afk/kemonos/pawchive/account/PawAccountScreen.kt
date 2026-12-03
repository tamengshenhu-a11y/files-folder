package su.afk.kemonos.pawchive.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pawchive.R
import su.afk.kemonos.ui.presenter.baseScreen.CenterBackTopBar
import su.afk.kemonos.ui.scroll.rememberRememberedScrollState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PawAccountScreen(
    state: PawAccountState,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onSiteUrl: (String) -> Unit,
    onFileHost: (String) -> Unit,
    onSaveUrls: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Scaffold(
        topBar = {
            CenterBackTopBar(
                title = stringResource(R.string.paw_account_title),
                onBack = {},
                showBack = false,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberRememberedScrollState("paw-account"))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.paw_settings))
            }
            if (state.signedIn) {
                Text(
                    text = stringResource(
                        R.string.paw_signed_in,
                        state.username.ifBlank { "—" },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = onSignOut) {
                    Text(stringResource(R.string.paw_sign_out))
                }
            } else {
                OutlinedTextField(
                    value = state.username,
                    onValueChange = onUsername,
                    label = { Text(stringResource(R.string.paw_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.password,
                    onValueChange = onPassword,
                    label = { Text(stringResource(R.string.paw_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.busy) {
                    CircularProgressIndicator()
                } else {
                    Button(
                        onClick = onSignIn,
                        enabled = state.username.isNotBlank() && state.password.isNotBlank(),
                    ) {
                        Text(stringResource(R.string.paw_sign_in))
                    }
                }
            }

            state.message?.let { message ->
                Text(
                    text = if (message == "rejected") {
                        stringResource(R.string.paw_wrong_password)
                    } else {
                        message
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.paw_source_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.paw_source_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = state.siteUrl,
                onValueChange = onSiteUrl,
                label = { Text(stringResource(R.string.paw_api_address)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.fileHost,
                onValueChange = onFileHost,
                label = { Text(stringResource(R.string.paw_file_host)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = onSaveUrls) { Text(stringResource(R.string.paw_save)) }
            if (state.urlSaved) {
                Text(
                    text = stringResource(R.string.paw_saved),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
