package su.afk.kemonos.pawchive.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.LocalDomainResolver
import su.afk.kemonos.preferences.domainResolver.SiteHostConfig
import su.afk.kemonos.ui.imageLoader.LocalAppImageLoader

/**
 * Debug builds only: the favourites list, signed in, with the creators given —
 * to check it on a device without a Pawchive account. Pictures point at an
 * address nothing listens on, so no request leaves the device.
 *
 * Opening a creator shows a stand-in page; back returns to the list the way the
 * app's navigation does: the list leaves the screen and comes back with its
 * saved state (scroll position, search), so keeping the place can be checked.
 */
@Composable
fun DebugCreatorsHost(creators: List<FavoriteArtist>) {
    val context = LocalContext.current
    val loader = remember { ImageLoader.Builder(context).build() }
    var sort by remember { mutableStateOf(CreatorSort.UPDATED_NEWEST) }
    var opened by remember { mutableStateOf<FavoriteArtist?>(null) }
    val saved = rememberSaveableStateHolder()
    CompositionLocalProvider(
        LocalAppImageLoader provides loader,
        LocalDomainResolver provides OfflineResolver,
    ) {
        val creator = opened
        if (creator == null) {
            saved.SaveableStateProvider(LIST_KEY) {
                CreatorsScreen(
                    state = CreatorsState(
                        signedIn = true,
                        creators = sortCreators(creators, sort),
                        sort = sort,
                        kindChoices = su.afk.kemonos.pawchive.download.PawFileKind.choices(driveSupported = true),
                    ),
                    onRefresh = {},
                    onOpenAccount = {},
                    onOpenCreator = { opened = it },
                    onDownloadCreator = { _, _ -> },
                    onSort = { sort = it },
                )
            }
        } else {
            BackHandler { opened = null }
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("(stand-in) ${creator.name}", style = MaterialTheme.typography.titleLarge)
                Button(onClick = { opened = null }) { Text("Back to the list") }
            }
        }
    }
}

private const val LIST_KEY = "creators"

private object OfflineResolver : IDomainResolver {
    private const val NOWHERE = "http://127.0.0.1:9"
    override fun selectedSite() = SelectedSite.P
    override fun baseUrlByService(service: String) = NOWHERE
    override fun imageBaseUrlByService(service: String) = NOWHERE
    override fun creatorImageBaseUrlByService(service: String) = NOWHERE
    override fun fileBaseUrlByService(service: String) = NOWHERE
    override fun hostConfig(site: SelectedSite) = SiteHostConfig(
        apiBaseUrl = "$NOWHERE/api/",
        rootUrl = NOWHERE,
        imageBaseUrl = NOWHERE,
        fileBaseUrl = NOWHERE,
        creatorImageBaseUrl = NOWHERE,
    )
}
