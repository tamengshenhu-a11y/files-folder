package su.afk.kemonos.lite

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import su.afk.kemonos.lite.shell.LiteShell
import javax.inject.Inject

@AndroidEntryPoint
class LiteActivity : ComponentActivity() {

    @Inject
    lateinit var shell: LiteShell

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent { shell.Content() }
    }
}
