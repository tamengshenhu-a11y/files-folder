package su.afk.kemonos.browseextract

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import su.afk.kemonos.browseextract.drive.DriveAccountsActivity
import su.afk.kemonos.browseextract.shell.AppShell
import su.afk.kemonos.pawchive.drive.DriveNotice
import su.afk.kemonos.pawchive.shell.PawShell
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var pawShell: PawShell

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        /** Download progress and the unpack result arrive as notifications. */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }

        setContent { AppShell(pawShell) }
        openDrivePrompt(intent)
    }

    /** The app is already open (singleTask) and the Drive notification was tapped. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openDrivePrompt(intent)
    }

    /** From the notification: Drive links wait for a Google account. */
    private fun openDrivePrompt(intent: Intent?) {
        if (intent?.getBooleanExtra(DriveNotice.EXTRA_DRIVE_PROMPT, false) != true) return
        intent.removeExtra(DriveNotice.EXTRA_DRIVE_PROMPT)
        startActivity(DriveAccountsActivity.intent(this, prompt = true))
    }

    private companion object {
        const val REQUEST_NOTIFICATIONS = 41
    }
}
