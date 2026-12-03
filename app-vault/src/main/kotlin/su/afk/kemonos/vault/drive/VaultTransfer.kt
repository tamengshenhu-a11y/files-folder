package su.afk.kemonos.vault.drive

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.SealedPlan
import java.io.File

/**
 * What an upload keeps between runs of the app, by the file's tag: the
 * session Drive gave it, the id it will have, and its plan's head (so the
 * bytes sent after a restart are the same as before).
 */
interface TransferMemory {
    fun session(tag: String): String?
    fun setSession(tag: String, url: String)
    fun dropSession(tag: String)
    fun id(tag: String): String?
    fun setId(tag: String, id: String)
    fun head(tag: String): ByteArray?
    fun setHead(tag: String, head: ByteArray)

    /** The file went up (or is not needed): nothing of it is kept. */
    fun forget(tag: String)
}

/**
 * Puts one encrypted file on Drive the quickest way its size allows:
 *
 * - up to [smallLimit] encrypted bytes: metadata and content in one request;
 * - larger: a resumable session, and the whole rest of the file in one
 *   request, so the stream never waits for an answer in the middle; a cut
 *   goes on from the byte Drive has.
 *
 * Each file gets an id made ahead ([VaultDriveApi.generateIds], fetched a
 * batch at a time), so a request sent again after a lost answer, or after the
 * app was closed, finds the file made the first time instead of making a
 * second one.
 *
 * Before a file starts, it must fit in the day's uploads ([budget], under
 * Drive's 750 GB a day) and in the account's storage ([room]); else nothing
 * of it is sent and [DriveLimitReached] says until when to wait. The pace of
 * the requests themselves is [VaultDriveApi.limits]'.
 */
class VaultTransfer(
    private val api: VaultDriveApi,
    private val memory: TransferMemory,
    private val smallLimit: Long = SMALL_LIMIT,
    /** Only to measure the old way in tests: bytes per request of a resumable upload. */
    private val chunk: Long = Long.MAX_VALUE,
    private val useIds: Boolean = true,
    private val budget: UploadBudget? = null,
    private val room: StorageRoom? = null,
) {
    private val ids = ArrayDeque<String>()
    private val idLock = Mutex()
    @Volatile private var idsRefused = false

    /** A fresh id for a new file; null when Drive will not make them (the file is made without one). */
    private suspend fun nextId(): String? {
        if (!useIds || idsRefused) return null
        return idLock.withLock {
            if (ids.isEmpty()) {
                runCatching { api.generateIds(ID_BATCH) }
                    .onSuccess { ids.addAll(it) }
                    .onFailure { if (it is DriveHttpException && !it.retryable) idsRefused = true }
            }
            ids.removeFirstOrNull()
        }
    }

    /**
     * The plan for [tag]: the one kept from an earlier start when it is for
     * this file still ([plainSize], [name]), else a new one from [make]. A
     * session started with other bytes cannot go on, so it is dropped then.
     */
    suspend fun prepare(tag: String, master: MasterKey, plainSize: Long, name: String, make: suspend () -> SealedPlan): SealedPlan {
        memory.head(tag)?.let { head ->
            val kept = runCatching { SealedPlan.of(master, head) }.getOrNull()
            if (kept != null && kept.plainSize == plainSize && kept.meta.name == name) return kept
        }
        memory.dropSession(tag)
        val plan = make()
        if (plan.cipherSize > smallLimit) memory.setHead(tag, plan.head)
        return plan
    }

    /**
     * Sends [plain] encrypted by [plan] into [parent] as [encryptedName].
     * [sent] gets the encrypted bytes Drive has (or is being sent) so far.
     */
    suspend fun send(
        tag: String,
        plan: SealedPlan,
        plain: File,
        encryptedName: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        sent: (Long) -> Unit = {},
    ): DriveEntry {
        val upload = EncryptedUpload.of(plan, plain)
        return reserved(upload.length, sent) { onSent ->
            val keptId = memory.id(tag)
            val id = keptId ?: nextId()?.also { memory.setId(tag, it) }
            sendNow(
                upload, encryptedName, parent, properties, modified, id,
                /** After a restart the file may already be there, made by a session whose answer was lost. */
                checkFirst = keptId != null,
                session = { memory.session(tag) },
                keep = { url -> if (url == null) memory.dropSession(tag) else memory.setSession(tag, url) },
                sent = onSent,
            )
        }
    }

    /**
     * An id for a new pack (null: Drive makes none). The caller keeps it
     * before [sendPack], so a pack whose answer was lost (the app closed) is
     * found on Drive afterwards instead of being sent twice.
     */
    suspend fun newId(): String? = nextId()

    /**
     * Sends many small files as one Drive file ([PackUpload]): one write for
     * all of them. Its upload session is kept only while this runs: after a
     * restart the files are packed anew (unless [id] shows it went up).
     */
    suspend fun sendPack(
        id: String?,
        upload: PackUpload,
        encryptedName: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        sent: (Long) -> Unit = {},
    ): DriveEntry = reserved(upload.length, sent) { onSent ->
        var session: String? = null
        sendNow(upload, encryptedName, parent, properties, modified, id, checkFirst = false, session = { session }, keep = { session = it }, sent = onSent)
    }

    /**
     * Holds the day's bytes and the account's room for [length] while [block]
     * sends, and gives back what did not go up.
     */
    private suspend fun reserved(length: Long, sent: (Long) -> Unit, block: suspend (sent: (Long) -> Unit) -> DriveEntry): DriveEntry {
        /** The day's bytes first: counted on the phone, it asks Drive nothing while it is full. */
        budget?.reserve(length)
        try {
            room?.reserve(length)
        } catch (full: Throwable) {
            budget?.refund(length)
            throw full
        }
        /** The furthest byte Drive was sent: what a failed upload still counts for. */
        var furthest = 0L
        try {
            val entry = block { at ->
                if (at > furthest) furthest = at
                sent(at)
            }
            room?.done(length)
            return entry
        } catch (failed: Throwable) {
            /** Also when the pass is cancelled: the room held must come back. */
            withContext(NonCancellable) { room?.release(length) }
            budget?.refund(length - furthest)
            throw failed
        }
    }

    private suspend fun sendNow(
        upload: SealedUpload,
        encryptedName: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        id: String?,
        checkFirst: Boolean,
        session: () -> String?,
        keep: (String?) -> Unit,
        sent: (Long) -> Unit,
    ): DriveEntry {
        if (upload.length <= smallLimit) {
            return api.uploadSmall(upload, encryptedName, parent, properties, modified, id, sent)
        }

        var url = session()
        var from: Long? = null
        if (url == null) {
            if (checkFirst && id != null) api.existing(id)?.let { return it }
            url = api.startUpload(upload, encryptedName, parent, properties, modified, id)
            keep(url)
            from = 0
        }
        var state = api.sendResumable(url, upload, from, sent, chunk)
        if (state is UploadState.Expired) {
            /** The session ran out (a week), Drive dropped it, or a 4xx asks to start again: the same bytes go in a new one. */
            keep(null)
            if (id != null) api.existing(id)?.let { return it }
            url = api.startUpload(upload, encryptedName, parent, properties, modified, id)
            keep(url)
            state = api.sendResumable(url, upload, 0, sent, chunk)
        }
        /** Started again and lost again: this file waits for the next pass, the others go on. */
        return (state as? UploadState.Done)?.entry ?: throw DriveHttpException(400, "sessionLost", "upload session lost twice")
    }

    companion object {
        /**
         * Encrypted size up to which a file goes in one request. Drive takes
         * "5 MB or less" that way; 4 MiB stays under it however MB is meant.
         */
        const val SMALL_LIMIT = 4L * 1024 * 1024
        private const val ID_BATCH = 200
    }
}
