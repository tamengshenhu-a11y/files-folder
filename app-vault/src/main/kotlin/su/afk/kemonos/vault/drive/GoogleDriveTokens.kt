package su.afk.kemonos.vault.drive

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.pawchive.drive.DriveToken
import su.afk.kemonos.pawchive.drive.DriveTokenSource
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What asking Google for access to an account's Drive gave. */
sealed interface DriveAuthorization {
    data class Granted(val token: String) : DriveAuthorization

    /** Google wants the person to confirm on screen first: launch [intent]. */
    data class NeedsScreen(val intent: PendingIntent) : DriveAuthorization

    data class Failed(val problem: DriveAuthProblem, val detail: String) : DriveAuthorization
}

/**
 * The same question through the older Play services API ([GoogleDriveTokens.legacy]).
 *
 * It answers "this app is not registered" by name, where the newer screen
 * just closes, and its own consent screen is a second way in.
 */
sealed interface LegacyAuthorization {
    data class Granted(val token: String) : LegacyAuthorization

    /** Play services' own consent screen: start [intent] for a result. */
    data class NeedsScreen(val intent: Intent) : LegacyAuthorization

    data class Failed(val problem: DriveAuthProblem, val detail: String) : LegacyAuthorization
}

enum class DriveAuthProblem {
    /** The app is not registered with Google for this package and signing key. */
    NOT_REGISTERED,

    /** No (usable) Google Play services on this device. */
    NO_PLAY_SERVICES,

    /** The person closed Google's screen. */
    CANCELLED,

    /** Google Play services has no such account on this device (removed from the phone's settings). */
    ACCOUNT_NOT_ON_DEVICE,

    OTHER,
}

/**
 * Drive access tokens for the Google accounts on this device, through Google
 * Play services (AuthorizationClient, read-only Drive scope).
 *
 * No password ever passes through the app: the person picks an account and
 * confirms on Google's own screen once; after that Play services hands out
 * tokens in the background, also to the download queue.
 *
 * Google only answers apps registered for their package name and signing
 * key (an Android OAuth client in a Google Cloud project, with the Drive API
 * enabled). Until that is done every request fails with [DriveAuthProblem.NOT_REGISTERED],
 * and only public Drive links are downloaded.
 */
@Singleton
class GoogleDriveTokens @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DriveTokenSource {

    private fun request(email: String, scope: String): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(scope)))
            .setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
            .build()

    /** Without a screen: what the queue uses. */
    override suspend fun token(account: String): DriveToken = when (val result = authorize(account)) {
        is DriveAuthorization.Granted -> DriveToken.Ready(result.token)
        is DriveAuthorization.NeedsScreen -> DriveToken.NeedsConfirm
        is DriveAuthorization.Failed ->
            if (result.problem == DriveAuthProblem.ACCOUNT_NOT_ON_DEVICE) DriveToken.NotOnDevice
            else DriveToken.Unavailable(result.problem.name + ": " + result.detail)
    }

    override suspend fun invalidate(token: String) {
        withContext(Dispatchers.IO) { runCatching { GoogleAuthUtil.clearToken(context, token) } }
    }

    /**
     * @param scope [DRIVE_READONLY] for links in posts; [DRIVE_FILE] for the
     * vault account, which writes the encrypted files and sees nothing else.
     */
    suspend fun authorize(email: String, scope: String = DRIVE_READONLY): DriveAuthorization {
        if (!playServicesReady()) return DriveAuthorization.Failed(DriveAuthProblem.NO_PLAY_SERVICES, "Google Play services")
        return try {
            /** Play services answers in a moment; one that never answers must not hold every request to Drive. */
            val result = withTimeoutOrNull(AUTH_TIMEOUT_MS) {
                Identity.getAuthorizationClient(context).authorize(request(email, scope)).await()
            } ?: return DriveAuthorization.Failed(DriveAuthProblem.OTHER, "Google Play services did not answer")
            interpret(result)
        } catch (error: ApiException) {
            failure(error)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DriveAuthorization.Failed(DriveAuthProblem.OTHER, error.javaClass.simpleName + ": " + error.message.orEmpty())
        }
    }

    /**
     * [GoogleAuthUtil.getToken] for [scope]: no screen of its own, but it
     * names the reason when Google refuses (UNREGISTERED_ON_API_CONSOLE when
     * no OAuth client has this package and signing key) and gives Play
     * services' older consent screen when one is needed.
     */
    suspend fun legacy(email: String, scope: String): LegacyAuthorization = withContext(Dispatchers.IO) {
        if (!playServicesReady()) return@withContext LegacyAuthorization.Failed(DriveAuthProblem.NO_PLAY_SERVICES, "Google Play services")
        try {
            /** Blocks until Play services answers: stopped (interrupted) when it takes too long. */
            val token = withTimeoutOrNull(AUTH_TIMEOUT_MS) {
                runInterruptible { GoogleAuthUtil.getToken(context, Account(email, GOOGLE_ACCOUNT_TYPE), "oauth2:$scope") }
            } ?: return@withContext LegacyAuthorization.Failed(DriveAuthProblem.OTHER, "Google Play services did not answer")
            LegacyAuthorization.Granted(token)
        } catch (error: UserRecoverableAuthException) {
            val intent = error.intent
            if (intent != null) LegacyAuthorization.NeedsScreen(intent)
            else LegacyAuthorization.Failed(DriveAuthProblem.OTHER, error.message.orEmpty())
        } catch (error: GoogleAuthException) {
            val detail = error.message.orEmpty()
            val problem = when {
                UNREGISTERED.any { it in detail } -> DriveAuthProblem.NOT_REGISTERED
                NO_SUCH_ACCOUNT_LEGACY in detail -> DriveAuthProblem.ACCOUNT_NOT_ON_DEVICE
                else -> DriveAuthProblem.OTHER
            }
            LegacyAuthorization.Failed(problem, detail)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LegacyAuthorization.Failed(DriveAuthProblem.OTHER, error.javaClass.simpleName + ": " + error.message.orEmpty())
        }
    }

    /** After Google's own screen came back. */
    fun fromScreen(data: Intent?): DriveAuthorization = try {
        interpret(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
    } catch (error: ApiException) {
        failure(error)
    }

    private fun interpret(result: AuthorizationResult): DriveAuthorization {
        val token = result.accessToken
        val screen = result.pendingIntent
        return when {
            result.hasResolution() && screen != null -> DriveAuthorization.NeedsScreen(screen)
            token != null -> DriveAuthorization.Granted(token)
            else -> DriveAuthorization.Failed(DriveAuthProblem.OTHER, "no token")
        }
    }

    private fun failure(error: ApiException): DriveAuthorization.Failed {
        val problem = when {
            error.statusCode == CommonStatusCodes.DEVELOPER_ERROR -> DriveAuthProblem.NOT_REGISTERED
            /**
             * An account that is not on the device comes back as CANCELED too
             * ("[28433] Cannot find a matching credential.", seen on an emulator
             * without that account, 2026-11-30): told apart by its message.
             */
            NO_SUCH_ACCOUNT in error.message.orEmpty() -> DriveAuthProblem.ACCOUNT_NOT_ON_DEVICE
            error.statusCode == CommonStatusCodes.CANCELED -> DriveAuthProblem.CANCELLED
            else -> DriveAuthProblem.OTHER
        }
        return DriveAuthorization.Failed(problem, "${error.statusCode} ${error.message.orEmpty()}".trim())
    }

    private fun playServicesReady(): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    /** What Google needs to register the app: its package and the SHA-1 of the key it is signed with. */
    fun registration(): DriveRegistration = DriveRegistration(
        packageName = context.packageName,
        sha1 = signingSha1(),
    )

    private fun signingSha1(): String? = runCatching {
        val pm = context.packageManager
        val certificate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                ?: return@runCatching null
            if (info.hasMultipleSigners()) info.apkContentsSigners.firstOrNull() else info.signingCertificateHistory.lastOrNull()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
        } ?: return@runCatching null
        MessageDigest.getInstance("SHA-1").digest(certificate.toByteArray()).joinToString(":") { "%02X".format(it) }
    }.getOrNull()

    companion object {
        const val DRIVE_READONLY = "https://www.googleapis.com/auth/drive.readonly"
        /** Only files this app made: the vault. */
        const val DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
        private const val NO_SUCH_ACCOUNT = "matching credential"
        private const val NO_SUCH_ACCOUNT_LEGACY = "BadUsername"
        /** Longest wait for Play services to give a token. */
        private const val AUTH_TIMEOUT_MS = 45_000L

        /** GoogleAuthUtil's words for an app Google does not know under this package and key. */
        private val UNREGISTERED = listOf("UNREGISTERED_ON_API_CONSOLE", "INVALID_AUDIENCE", "INVALID_CLIENT_ID")
    }
}

data class DriveRegistration(val packageName: String, val sha1: String?)

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}
