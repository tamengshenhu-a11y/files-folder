package su.afk.kemonos.lite.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Аккаунт и адрес источника.
 *
 * Два дела на одном экране потому, что других настроек у этой сборки нет: и
 * то и другое нужно ровно тогда, когда что-то перестало работать.
 */
@Composable
internal fun LiteAccountScreen(
    state: LiteAccountState,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onSiteUrl: (String) -> Unit,
    onFileHost: (String) -> Unit,
    onSaveUrls: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = "Account", style = MaterialTheme.typography.titleMedium)

        if (state.signedIn) {
            Text(
                text = "Signed in as " + state.username.ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = onSignOut) { Text("Sign out") }
        } else {
            OutlinedTextField(
                value = state.username,
                onValueChange = onUsername,
                label = { Text("Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.password,
                onValueChange = onPassword,
                label = { Text("Password") },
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
                    Text("Sign in")
                }
            }
        }

        state.message?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        Text(text = "Source address", style = MaterialTheme.typography.titleMedium)
        Text(
            text = "Change these when the site moves to a new domain.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = state.siteUrl,
            onValueChange = onSiteUrl,
            label = { Text("API address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = state.fileHost,
            onValueChange = onFileHost,
            label = { Text("File host (optional)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(onClick = onSaveUrls) { Text("Save") }

        if (state.urlSaved) {
            Text(
                text = "Saved",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
