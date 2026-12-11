package su.afk.kemonos.vault.store

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.NameCipher
import su.afk.kemonos.vault.crypto.PassphraseWrap
import su.afk.kemonos.vault.crypto.Primitives
import su.afk.kemonos.vault.drive.DriveAuth
import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveAuthProblem
import su.afk.kemonos.vault.drive.DriveAuthorization
import su.afk.kemonos.vault.drive.DriveEntry
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.GoogleDriveTokens
import su.afk.kemonos.vault.drive.LegacyAuthorization
import su.afk.kemonos.vault.drive.VaultDriveApi
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Where the vault stands on this phone. */
sealed interface VaultStatus {
    /** No Google account chosen for saving yet. */
    data object NoAccount : VaultStatus

    data class Checking(val account: String) : VaultStatus

    /** Google wants the person to allow access once, on its own screen. */
    data class NeedsConsent(val account: String) : VaultStatus

    /** Google does not know this app yet (OAuth client not registered), or no Play services. */
    data class NotRegistered(val account: String, val detail: String) : VaultStatus

    /** No vault on this account's Drive yet: one is created with a new passphrase. */
    data class Missing(val account: String) : VaultStatus

    /** The vault is on Drive; this phone needs the passphrase once. */
    data class Locked(val account: String, val vaultId: String) : VaultStatus

    data class Ready(val account: String, val vaultId: String) : VaultStatus

    data class Failed(val account: String, val message: String) : VaultStatus
}

/** The vault's ids on Drive (not secret). */
data class VaultPlace(val vaultId: String, val rootId: String, val keyFileId: String)

/**
 * The vault: which Google account it is in, its key, and the Drive API to reach it.
 *
 * Drive holds a folder "Pfile vault" with the key file (master key sealed
 * with the passphrase) and every file encrypted, names included. This phone
 * holds the master key sealed by the Android Keystore ([LocalKeyStore]).
 */
@Singleton
class VaultSession @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val tokens: GoogleDriveTokens,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val localKeys = LocalKeyStore(context)
    private val lock = Mutex()

    private val _status = MutableStateFlow<VaultStatus>(VaultStatus.NoAccount)
    val status: StateFlow<VaultStatus> = _status.asStateFlow()

    /** Google's consent screen waiting to be shown ([NeedsConsent][VaultStatus.NeedsConsent]). */
    private val _consent = MutableStateFlow<PendingIntent?>(null)
    val consent: StateFlow<PendingIntent?> = _consent.asStateFlow()

    /** Play services' older consent screen, for when the newer one closes at once ([GoogleDriveTokens.legacy]). */
    private val _legacyConsent = MutableStateFlow<Intent?>(null)
    val legacyConsent: StateFlow<Intent?> = _legacyConsent.asStateFlow()

    /** The newer screen closed without an answer once: the older one is offered from then on. */
    @Volatile private var preferLegacyScreen = false

    @Volatile private var master: MasterKey? = null
    @Volatile private var names: NameCipher? = null

    val account: String? get() = prefs.getString(KEY_ACCOUNT, null)

    val place: VaultPlace?
        get() {
            val vault = prefs.getString(KEY_VAULT, null) ?: return null
            val root = prefs.getString(KEY_ROOT, null) ?: return null
            val key = prefs.getString(KEY_FILE, null) ?: return null
            return VaultPlace(vault, root, key)
        }

    /**
     * The last token, kept for the requests that follow: asking Play services
     * is a round trip to another process, and uploads at full speed make many
     * requests a second. Google's tokens last an hour; a refused one is
     * dropped at once ([DriveAuth.invalidate]) and the next request asks anew.
     */
    private class KeptToken(val email: String, val token: String, val at: Long)

    @Volatile private var kept: KeptToken? = null
    private val tokenLock = kotlinx.coroutines.sync.Mutex()

    private val auth = object : DriveAuth {
        override suspend fun token(): String {
            val email = account ?: throw DriveAuthException("no account")
            fresh(email)?.let { return it }
            return tokenLock.withLock {
                fresh(email) ?: run {
                    /** Asked a moment ago without an answer: the others waiting here do not each wait as long again. */
                    val failed = lastFailure
                    if (failed != null && System.currentTimeMillis() - failed.first < FAILURE_KEEP_MS) throw java.io.IOException(failed.second)
                    try {
                        ask(email).also {
                            kept = KeptToken(email, it, System.currentTimeMillis())
                            lastFailure = null
                        }
                    } catch (error: java.io.IOException) {
                        if (error !is DriveAuthException) lastFailure = System.currentTimeMillis() to (error.message ?: "token")
                        throw error
                    }
                }
            }
        }

        @Volatile private var lastFailure: Pair<Long, String>? = null

        private fun fresh(email: String): String? =
            kept?.takeIf { it.email == email && System.currentTimeMillis() - it.at < TOKEN_KEEP_MS }?.token

        private suspend fun ask(email: String): String {
            return when (val result = tokens.authorize(email, GoogleDriveTokens.DRIVE_FILE)) {
                is DriveAuthorization.Granted -> result.token
                is DriveAuthorization.NeedsScreen -> {
                    /**
                     * Asked the older way before any screen: a grant given on the
                     * older screen is used, and an app Google does not know is
                     * told as such instead of a screen that closes at once.
                     */
                    when (val legacy = tokens.legacy(email, GoogleDriveTokens.DRIVE_FILE)) {
                        is LegacyAuthorization.Granted -> return legacy.token
                        is LegacyAuthorization.NeedsScreen -> if (preferLegacyScreen) {
                            _legacyConsent.value = legacy.intent
                            throw DriveAuthException("consent needed", needsScreen = true)
                        }
                        is LegacyAuthorization.Failed -> if (legacy.problem == DriveAuthProblem.NOT_REGISTERED) {
                            throw DriveAuthException(REGISTRATION + legacy.problem.name + ": " + legacy.detail)
                        }
                    }
                    _consent.value = result.intent
                    throw DriveAuthException("consent needed", needsScreen = true)
                }
                is DriveAuthorization.Failed -> when (val legacy = tokens.legacy(email, GoogleDriveTokens.DRIVE_FILE)) {
                    is LegacyAuthorization.Granted -> legacy.token
                    is LegacyAuthorization.NeedsScreen -> {
                        _legacyConsent.value = legacy.intent
                        throw DriveAuthException("consent needed", needsScreen = true)
                    }
                    is LegacyAuthorization.Failed -> {
                        val problem = if (legacy.problem == DriveAuthProblem.OTHER) result.problem else legacy.problem
                        /**
                         * No answer, no network, Play services busy: not something
                         * the person has to fix, so the request is tried again
                         * like a lost connection (before, the sending stopped
                         * until the next kick).
                         */
                        if (problem == DriveAuthProblem.OTHER) {
                            throw java.io.IOException("Google の認証が一時的に使えません: ${result.detail} / ${legacy.detail}")
                        }
                        throw DriveAuthException(
                            (if (problem == DriveAuthProblem.NOT_REGISTERED || problem == DriveAuthProblem.NO_PLAY_SERVICES) REGISTRATION else "") +
                                problem.name + ": " + result.detail + " / " + legacy.detail,
                        )
                    }
                }
            }
        }

        override suspend fun invalidate(token: String) {
            if (kept?.token == token) kept = null
            tokens.invalidate(token)
        }
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    val api: VaultDriveApi = VaultDriveApi(http, auth)

    init {
        val email = account
        val place = place
        if (email != null && place != null) {
            master = localKeys.load(place.vaultId)
            names = master?.let(::NameCipher)
        }
        _status.value = when {
            email == null -> VaultStatus.NoAccount
            place != null && master != null -> VaultStatus.Ready(email, place.vaultId)
            place != null -> VaultStatus.Locked(email, place.vaultId)
            else -> VaultStatus.Checking(email)
        }
    }

    /** The key, when the vault is open on this phone. */
    fun key(): MasterKey? = master

    fun nameCipher(): NameCipher? = names

    val isReady: Boolean get() = _status.value is VaultStatus.Ready

    fun consentShown() {
        _consent.value = null
    }

    fun legacyConsentShown() {
        _legacyConsent.value = null
    }

    /**
     * Google's newer screen came back without access (it often closes at once
     * when something is wrong). Asks the older way, which names the reason:
     *
     * @return null when access is there now or the older screen is offered
     *         (the vault is then looked for again); else what to tell the person.
     */
    suspend fun afterScreenFailed(problem: DriveAuthProblem, detail: String): String? {
        val email = account ?: return null
        preferLegacyScreen = true
        return when (val legacy = tokens.legacy(email, GoogleDriveTokens.DRIVE_FILE)) {
            is LegacyAuthorization.Granted -> {
                probe()
                null
            }
            is LegacyAuthorization.NeedsScreen -> {
                _status.value = VaultStatus.NeedsConsent(email)
                _legacyConsent.value = legacy.intent
                null
            }
            is LegacyAuthorization.Failed -> when {
                legacy.problem == DriveAuthProblem.NOT_REGISTERED || problem == DriveAuthProblem.NOT_REGISTERED -> {
                    _status.value = VaultStatus.NotRegistered(email, "${problem.name}: $detail / ${legacy.problem.name}: ${legacy.detail}")
                    null
                }
                else -> "Google ドライブへのアクセスが許可されませんでした（${problem.name}: $detail / ${legacy.problem.name}: ${legacy.detail}）"
            }
        }
    }

    /** A different account: the vault there is a different one. Files waiting to upload stay and go there. */
    fun setAccount(email: String) {
        if (email == account && _status.value !is VaultStatus.NoAccount) return
        prefs.edit().clear().putString(KEY_ACCOUNT, email).commit()
        kept = null
        forgetKey()
        _status.value = VaultStatus.Checking(email)
    }

    /**
     * Looks on Drive for the vault (once Google allows access). Cheap when the
     * vault is already open here: nothing is asked.
     */
    suspend fun probe(): VaultStatus = lock.withLock {
        val email = account ?: return@withLock VaultStatus.NoAccount.also { _status.value = it }
        val known = place
        if (known != null && master != null) return@withLock VaultStatus.Ready(email, known.vaultId).also { _status.value = it }
        _status.value = VaultStatus.Checking(email)
        val next = try {
            val found = findVault()
            when {
                found == null -> VaultStatus.Missing(email)
                else -> {
                    remember(found)
                    VaultStatus.Locked(email, found.vaultId)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            problemStatus(email, error)
        }
        _status.value = next
        next
    }

    private fun problemStatus(email: String, error: Exception): VaultStatus = when {
        error is DriveAuthException && error.needsScreen -> VaultStatus.NeedsConsent(email)
        error is DriveAuthException && error.message.orEmpty().startsWith(REGISTRATION) ->
            VaultStatus.NotRegistered(email, error.message.orEmpty().removePrefix(REGISTRATION))
        error is DriveHttpException && error.code == 0 -> VaultStatus.Failed(email, "通信できません。ネットワークを確かめてください。")
        else -> VaultStatus.Failed(email, error.message ?: error.javaClass.simpleName)
    }

    /** The vault folder this app made in the account, with its key file; the oldest if there are several. */
    private suspend fun findVault(): VaultPlace? {
        val roots = api.list("appProperties has { key='$PROP_ROOT' and value='1' } and trashed = false")
            .filter { it.isFolder }
            .sortedBy { it.createdTime ?: it.modifiedTime ?: "" }
        for (root in roots) {
            val vaultId = root.appProperties[PROP_VAULT] ?: continue
            val keyFile = api.children(root.id, KEY_FILE_NAME).firstOrNull() ?: continue
            return VaultPlace(vaultId, root.id, keyFile.id)
        }
        return null
    }

    /** This Drive has a vault already, sealed with another passphrase: the person opens it with that one. */
    class VaultExistsException : IllegalStateException("この Google ドライブには保管庫がすでにあります。作ったときのパスフレーズで開いてください")

    /** Makes the vault on Drive with [passphrase]. true: made; false: the one already there opened with it. */
    suspend fun create(passphrase: CharArray): Result<Boolean> = lock.withLock {
        val email = account ?: return@withLock Result.failure(IllegalStateException("no account"))
        runCatching {
            /**
             * A vault already there (made by an earlier try whose answer was
             * lost, or by another phone) is opened with its passphrase: a
             * second vault would hide the files of the first.
             */
            findVault()?.let { found ->
                remember(found)
                val wrapped = PassphraseWrap.decode(api.readSmall(found.keyFileId))
                val key = wrapped?.let { withContext(Dispatchers.Default) { PassphraseWrap.unwrap(it, passphrase) } }
                if (key != null) {
                    withContext(Dispatchers.IO) { open(found, key) }
                    _status.value = VaultStatus.Ready(email, found.vaultId)
                    return@runCatching false
                }
                _status.value = VaultStatus.Locked(email, found.vaultId)
                throw VaultExistsException()
            }
            withContext(Dispatchers.Default) {
                val key = MasterKey.generate()
                val vaultId = Primitives.toB64Url(Primitives.randomBytes(12))
                val wrapped = PassphraseWrap.wrap(key, passphrase, vaultId)
                val root = api.createFolder(ROOT_NAME, null, mapOf(PROP_ROOT to "1", PROP_VAULT to vaultId))
                val keyFile = api.createKeyFile(KEY_FILE_NAME, root.id, PassphraseWrap.encode(wrapped), mapOf(PROP_KEY to "1", PROP_VAULT to vaultId))
                val placed = VaultPlace(vaultId, root.id, keyFile.id)
                remember(placed)
                open(placed, key)
                _status.value = VaultStatus.Ready(email, vaultId)
            }
            true
        }.onFailure { error ->
            if (error is CancellationException) throw error
            /** The vault there is shown locked, ready for its own passphrase. */
            if (error is Exception && error !is VaultExistsException) _status.value = problemStatus(email, error)
        }
    }

    /** Opens the vault with its passphrase. false: wrong passphrase. */
    suspend fun unlock(passphrase: CharArray): Result<Boolean> = lock.withLock {
        val email = account ?: return@withLock Result.failure(IllegalStateException("no account"))
        val placed = place ?: return@withLock Result.failure(IllegalStateException("no vault"))
        runCatching {
            val wrapped = PassphraseWrap.decode(api.readSmall(placed.keyFileId)) ?: error("鍵ファイルを読めません")
            val key = withContext(Dispatchers.Default) { PassphraseWrap.unwrap(wrapped, passphrase) } ?: return@runCatching false
            /** Keystore and a prefs commit: off the main thread. */
            withContext(Dispatchers.IO) { open(placed, key) }
            _status.value = VaultStatus.Ready(email, placed.vaultId)
            true
        }.onFailure { if (it is CancellationException) throw it }
    }

    /** Seals the same master key with a new passphrase. false: the current one is wrong. */
    suspend fun changePassphrase(current: CharArray, next: CharArray): Result<Boolean> = lock.withLock {
        val placed = place ?: return@withLock Result.failure(IllegalStateException("no vault"))
        runCatching {
            val wrapped = PassphraseWrap.decode(api.readSmall(placed.keyFileId)) ?: error("鍵ファイルを読めません")
            val key = withContext(Dispatchers.Default) { PassphraseWrap.unwrap(wrapped, current) } ?: return@runCatching false
            val rewrapped = withContext(Dispatchers.Default) { PassphraseWrap.wrap(key, next, placed.vaultId) }
            api.replaceKeyFile(placed.keyFileId, PassphraseWrap.encode(rewrapped))
            key.destroy()
            true
        }.onFailure { if (it is CancellationException) throw it }
    }

    /** Takes the key off this phone; the vault on Drive stays. The passphrase opens it again. */
    fun lockHere() {
        val email = account ?: return
        val placed = place
        forgetKey()
        _status.value = if (placed != null) VaultStatus.Locked(email, placed.vaultId) else VaultStatus.Checking(email)
    }

    private fun open(placed: VaultPlace, key: MasterKey) {
        localKeys.save(placed.vaultId, key)
        master = key
        names = NameCipher(key)
        listeners.forEach { it() }
    }

    private fun forgetKey() {
        localKeys.clear()
        master = null
        names = null
        listeners.forEach { it() }
    }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Called when the key changes (opened, locked, other account). */
    fun onKeyChanged(listener: () -> Unit) {
        listeners += listener
    }

    private fun remember(found: VaultPlace) {
        prefs.edit()
            .putString(KEY_VAULT, found.vaultId)
            .putString(KEY_ROOT, found.rootId)
            .putString(KEY_FILE, found.keyFileId)
            .commit()
    }

    /** Properties every vault item carries on Drive: which vault it is in, folder or file, plain size. */
    /** Properties of a pack of small files: its directory goes with them ([VaultPack.toProperties]). */
    fun propertiesForPack(sealedDirectory: ByteArray): Map<String, String> {
        val vaultId = place?.vaultId ?: error("vault not open")
        return mapOf(PROP_VAULT to vaultId, PROP_KIND to KIND_PACK) + su.afk.kemonos.vault.crypto.VaultPack.toProperties(sealedDirectory)
    }

    fun propertiesFor(folder: Boolean, plainSize: Long = -1): Map<String, String> {
        val vaultId = place?.vaultId ?: error("vault not open")
        return buildMap {
            put(PROP_VAULT, vaultId)
            put(PROP_KIND, if (folder) "d" else "f")
            if (!folder && plainSize >= 0) put(PROP_PLAIN_SIZE, plainSize.toString())
        }
    }

    companion object {
        /** The folder in the person's Drive: its name is the only thing there in the clear. */
        const val ROOT_NAME = "Pfile vault"
        /** Less than a token's hour, so one is not used just as it runs out. */
        private const val TOKEN_KEEP_MS = 45 * 60_000L
        /** A token that could not be had is not asked for again before this. */
        private const val FAILURE_KEEP_MS = 30_000L
        const val KEY_FILE_NAME = "vault.key"

        const val PROP_ROOT = "pvroot"
        const val PROP_KEY = "pvkey"
        const val PROP_VAULT = "pv"
        const val PROP_KIND = "pk"
        const val PROP_PLAIN_SIZE = "ps"
        /** [PROP_KIND] of a pack of small files. */
        const val KIND_PACK = "p"

        private const val PREFS = "vault_session"
        private const val KEY_ACCOUNT = "account"
        private const val KEY_VAULT = "vault_id"
        private const val KEY_ROOT = "root_id"
        private const val KEY_FILE = "key_file_id"
        private const val REGISTRATION = "registration:"

        fun nodeOf(entry: DriveEntry, names: NameCipher): VNode? {
            val name = names.decrypt(entry.name) ?: return null
            val parent = entry.parents.firstOrNull() ?: return null
            val folder = entry.isFolder
            return VNode(
                id = entry.id,
                parent = parent,
                name = name,
                folder = folder,
                size = if (folder) -1 else entry.appProperties[PROP_PLAIN_SIZE]?.toLongOrNull() ?: entry.bytes,
                modified = entry.modifiedMs,
            )
        }
    }
}
