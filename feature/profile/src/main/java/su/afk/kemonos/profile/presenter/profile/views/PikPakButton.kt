package su.afk.kemonos.profile.presenter.profile.views

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import su.afk.kemonos.ui.R

@Composable
internal fun PikPakButton(
    onClick: () -> Unit,
) {
    ProfileActionCard(
        title = stringResource(R.string.profile_pikpak),
        icon = Icons.Outlined.CloudUpload,
        onClick = onClick,
    )
}
