package su.afk.kemonos.pikpak.presenter.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import su.afk.kemonos.pikpak.R
import su.afk.kemonos.pikpak.presenter.PikPakSignInError
import su.afk.kemonos.pikpak.presenter.PikPakSignInMode
import su.afk.kemonos.pikpak.presenter.PikPakState
import su.afk.kemonos.ui.uiUtils.size.formatBytes

@Composable
internal fun PikPakAccountCard(
    state: PikPakState.State,
    onEvent: (PikPakState.Event) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.pikpak_account_title),
                style = MaterialTheme.typography.titleMedium,
            )

            val account = state.account
            if (account != null) {
                SignedIn(state = state, onEvent = onEvent)
            } else {
                SignInForm(state = state, onEvent = onEvent)
            }
        }
    }
}

@Composable
private fun SignedIn(
    state: PikPakState.State,
    onEvent: (PikPakState.Event) -> Unit,
) {
    val account = state.account ?: return

    Text(
        text = account.displayName
            ?: account.email
            ?: stringResource(R.string.pikpak_account_connected),
        style = MaterialTheme.typography.bodyLarge,
    )

    state.quota?.let { (usage, limit) ->
        Text(
            text = stringResource(
                R.string.pikpak_quota_format,
                formatBytes(usage),
                formatBytes(limit),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    OutlinedButton(onClick = { onEvent(PikPakState.Event.SignOut) }) {
        Text(stringResource(R.string.pikpak_sign_out))
    }
}

@Composable
private fun SignInForm(
    state: PikPakState.State,
    onEvent: (PikPakState.Event) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = state.signInMode == PikPakSignInMode.REFRESH_TOKEN,
            onClick = { onEvent(PikPakState.Event.SelectSignInMode(PikPakSignInMode.REFRESH_TOKEN)) },
            label = { Text(stringResource(R.string.pikpak_sign_in_mode_token)) },
        )
        FilterChip(
            selected = state.signInMode == PikPakSignInMode.PASSWORD,
            onClick = { onEvent(PikPakState.Event.SelectSignInMode(PikPakSignInMode.PASSWORD)) },
            label = { Text(stringResource(R.string.pikpak_sign_in_mode_password)) },
        )
    }

    when (state.signInMode) {
        PikPakSignInMode.REFRESH_TOKEN -> {
            OutlinedTextField(
                value = state.inputToken,
                onValueChange = { onEvent(PikPakState.Event.InputTokenChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.pikpak_refresh_token_label)) },
                supportingText = { Text(stringResource(R.string.pikpak_refresh_token_hint)) },
                visualTransformation = PasswordVisualTransformation(),
            )
        }

        PikPakSignInMode.PASSWORD -> {
            OutlinedTextField(
                value = state.inputLogin,
                onValueChange = { onEvent(PikPakState.Event.InputLoginChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.pikpak_login_label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            )
            OutlinedTextField(
                value = state.inputPassword,
                onValueChange = { onEvent(PikPakState.Event.InputPasswordChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.pikpak_password_label)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
        }
    }

    state.signInError?.let { error ->
        Text(
            text = stringResource(error.messageRes()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = { onEvent(PikPakState.Event.SignIn) },
            enabled = state.canSignIn,
        ) {
            Text(stringResource(R.string.pikpak_sign_in))
        }
        if (state.isSigningIn) {
            CircularProgressIndicator(modifier = Modifier.padding(4.dp))
        }
    }
}

private fun PikPakSignInError.messageRes(): Int = when (this) {
    PikPakSignInError.INVALID_CREDENTIALS -> R.string.pikpak_error_invalid_credentials
    PikPakSignInError.CAPTCHA_REQUIRED -> R.string.pikpak_error_captcha_required
    PikPakSignInError.UNKNOWN -> R.string.pikpak_error_unknown
}
