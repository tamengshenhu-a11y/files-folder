package su.afk.kemonos.browseextract.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import su.afk.kemonos.browseextract.ui.AppTheme
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.pawchive.home.DebugCreatorsHost

/**
 * Debug builds only: the favourite creators list with made-up creators, to
 * check search without a Pawchive account. Started from adb; the DUMP
 * permission keeps other apps out.
 *
 *   adb shell am start -n su.afk.kemonos.browseextract/.debug.DebugCreatorsActivity
 */
class DebugCreatorsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface { DebugCreatorsHost(sampleCreators()) }
            }
        }
    }
}

private fun sampleCreators(): List<FavoriteArtist> {
    val named = listOf(
        "hamu_studio", "ハムスタジオ", "Ringo Works", "りんご工房", "Café Lumière", "がらくた工房",
        "ﾃｽﾄ作者", "Blue Harbor", "そらまめ堂", "Kaze no Oto", "やまねこ舎", "Moss & Fern",
    )
    val services = listOf("fanbox", "patreon", "fantia")
    val all = named + (1..18).map { "Sample Creator %02d".format(it) }
    return all.mapIndexed { index, name ->
        val id = (48_200 + index * 37).toString()
        FavoriteArtist(
            favedSeq = index,
            id = id,
            indexed = "",
            lastImported = "",
            name = name,
            publicId = id,
            relationId = index,
            service = services[index % services.size],
            updated = "2026-11-%02dT10:00:00".format(28 - index % 28),
        )
    }
}
