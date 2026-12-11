package su.afk.kemonos.vault.drive

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import su.afk.kemonos.vault.crypto.PackPlan
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.store.DeviceLoad
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** A file or folder as Drive reports it. */
@Serializable
data class DriveEntry(
    val id: String,
    val name: String = "",
    val mimeType: String = "",
    val parents: List<String> = emptyList(),
    /** Bytes on Drive, as a string (Drive's way); null for folders. */
    val size: String? = null,
    val modifiedTime: String? = null,
    val createdTime: String? = null,
    val appProperties: Map<String, String> = emptyMap(),
) {
    val isFolder: Boolean get() = mimeType == FOLDER_MIME
    val bytes: Long get() = size?.toLongOrNull() ?: -1L
    val modifiedMs: Long get() = parseTime(modifiedTime ?: createdTime)

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"

        fun parseTime(text: String?): Long {
            if (text.isNullOrBlank()) return 0L
            return runCatching { rfc3339().parse(text)?.time }.getOrNull()
                ?: runCatching { rfc3339NoMillis().parse(text)?.time }.getOrNull()
                ?: 0L
        }

        fun formatTime(ms: Long): String = rfc3339().format(Date(ms))

        private fun rfc3339() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        private fun rfc3339NoMillis() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }
}

@Serializable
private data class GeneratedIds(val ids: List<String> = emptyList())

@Serializable
private data class AboutAnswer(val storageQuota: Quota? = null, val maxUploadSize: String? = null) {
    @Serializable
    data class Quota(val limit: String? = null, val usage: String? = null)
}

@Serializable
private data class DrivePage(val files: List<DriveEntry> = emptyList(), val nextPageToken: String? = null)

/** Access tokens for the vault account (Drive scope `drive.file`). */
interface DriveAuth {
    /** Throws [DriveAuthException] when there is no token to be had without the person. */
    suspend fun token(): String

    suspend fun invalidate(token: String)
}

class DriveAuthException(message: String, val needsScreen: Boolean = false) : IOException(message)

/**
 * Drive answered with an error. [code] 0: no answer (network). [retryAfterMs]:
 * how long Drive asked to wait, when it said.
 */
class DriveHttpException(
    val code: Int,
    val reason: String?,
    message: String,
    val retryAfterMs: Long? = null,
) : IOException(message) {
    /** "Too fast": 429, or 403 with a rate-limit reason. Tried again after a pause, at a slower pace. */
    val rateLimited: Boolean
        get() = code == 429 || reason == "rateLimitExceeded" || reason == "userRateLimitExceeded"

    /** The project's requests for the day are spent (until midnight Pacific time). */
    val dailyLimit: Boolean get() = reason == "dailyLimitExceeded"

    /** The account's storage is full. */
    val storageFull: Boolean get() = reason == "storageQuotaExceeded" || reason == "quotaExceeded"

    /** A limit of Drive's folders or items: this file cannot go where it was meant to. */
    val shapeLimit: Boolean get() = reason in SHAPE_REASONS

    val retryable: Boolean
        get() = code == 0 || code == 408 || code >= 500 || rateLimited || reason == "backendError"

    private companion object {
        val SHAPE_REASONS = setOf(
            "numChildrenInNonRootLimitExceeded",
            "myDriveHierarchyDepthLimitExceeded",
            "activeItemCreationLimitExceeded",
            "teamDriveFileLimitExceeded",
        )
    }
}

/**
 * Encrypted bytes to upload: the only thing [VaultDriveApi] sends as file
 * content. They are made as they are sent ([writeRange]), the same bytes
 * every time, so nothing plain can go up, no encrypted copy is kept on the
 * phone, and a cut-off upload goes on from any byte.
 */
interface SealedUpload {
    val length: Long

    /** Writes encrypted bytes [from] until [until] (exclusive); [sent] gets each part's length. */
    fun writeRange(from: Long, until: Long, output: OutputStream, sent: (Int) -> Unit = {})
}

/**
 * One file in the vault format, made by its [SealedPlan] (header, sealed
 * meta, then each segment encrypted from the plain file). Made only by
 * [of], which checks the plain file is the one planned.
 */
class EncryptedUpload private constructor(val plan: SealedPlan, private val plain: File) : SealedUpload {
    override val length: Long get() = plan.cipherSize

    override fun writeRange(from: Long, until: Long, output: OutputStream, sent: (Int) -> Unit) {
        RandomAccessFile(plain, "r").use { raf -> plan.writeRange(raf, from, until, output, sent) }
    }

    companion object {
        fun of(plan: SealedPlan, plain: File): EncryptedUpload {
            if (!plain.isFile || plain.length() != plan.plainSize) throw IOException("not the file that was planned")
            return EncryptedUpload(plan, plain)
        }
    }
}

/** Many small files in one Drive file ([PackPlan]); made only by [of], which checks every file is the one planned. */
class PackUpload private constructor(val pack: PackPlan) : SealedUpload {
    override val length: Long get() = pack.length

    override fun writeRange(from: Long, until: Long, output: OutputStream, sent: (Int) -> Unit) =
        pack.writeRange(from, until, output, sent)

    companion object {
        fun of(pack: PackPlan): PackUpload {
            pack.files.zip(pack.plans).forEach { (file, plan) ->
                if (!file.isFile || file.length() != plan.plainSize) throw IOException("not the file that was planned")
            }
            return PackUpload(pack)
        }
    }
}

/** Where a resumable upload stands. */
sealed interface UploadState {
    data class Done(val entry: DriveEntry) : UploadState
    /** Drive has the first [received] bytes. */
    data class Partial(val received: Long) : UploadState
    /** The session is gone (expired, about a week): start over. */
    data object Expired : UploadState
}

/**
 * Drive API v3, only what the vault needs.
 *
 * Scope `drive.file`: the app sees only the files it made itself, nothing
 * else in the person's Drive.
 *
 * Every request first waits its turn in [limits], which keeps the app inside
 * Drive's limits. Should Drive still say "too fast", every request pauses as
 * Google asks (2^n seconds plus up to a second, at most 64) and the pace
 * drops; other busy answers (5xx, a lost connection) are tried again after
 * the same pause; an expired token is renewed once.
 */
class VaultDriveApi(
    client: OkHttpClient,
    private val auth: DriveAuth,
    private val base: String = "https://www.googleapis.com",
    private val pause: suspend (Long) -> Unit = { delay(it) },
    val limits: DriveLimits = DriveLimits(),
    private val random: Random = Random.Default,
) {
    /** Drive's 308 "resume incomplete" must reach the code, not be followed. */
    private val client: OkHttpClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /**
     * File content goes over HTTP/1.1, one connection per upload: uploads at
     * the same time each get their own TCP stream instead of sharing one
     * HTTP/2 connection (and its flow-control window), which keeps a lossy
     * mobile link full. Long reads: Drive answers only once it has put a big
     * file together.
     */
    private val uploads: OkHttpClient = this.client.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(UPLOAD_CONNECTIONS, 5, TimeUnit.MINUTES))
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(2, TimeUnit.MINUTES)
        .build()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    suspend fun get(id: String): DriveEntry = call(DriveCall.READ, "GET", "$base/drive/v3/files/$id?fields=${enc(FIELDS)}") { body ->
        json.decodeFromString(DriveEntry.serializer(), body)
    }

    /** The account's storage and the largest file Drive takes. */
    suspend fun about(): DriveRoom =
        call(DriveCall.READ, "GET", "$base/drive/v3/about?fields=${enc("storageQuota(limit,usage),maxUploadSize")}") { body ->
            val about = json.decodeFromString(AboutAnswer.serializer(), body)
            DriveRoom(
                limit = about.storageQuota?.limit?.toLongOrNull(),
                usage = about.storageQuota?.usage?.toLongOrNull() ?: 0L,
                maxUploadSize = about.maxUploadSize?.toLongOrNull(),
            )
        }

    /** Every match of [query], page by page (1000 a page). */
    suspend fun list(query: String, onPage: (List<DriveEntry>) -> Unit = {}): List<DriveEntry> {
        val all = mutableListOf<DriveEntry>()
        var token: String? = null
        do {
            val url = buildString {
                append("$base/drive/v3/files?spaces=drive&pageSize=1000")
                append("&q=").append(enc(query))
                append("&fields=").append(enc("nextPageToken,files($FIELDS)"))
                token?.let { append("&pageToken=").append(enc(it)) }
            }
            val page = call(DriveCall.LIST, "GET", url) { json.decodeFromString(DrivePage.serializer(), it) }
            all += page.files
            onPage(page.files)
            token = page.nextPageToken
        } while (token != null)
        return all
    }

    suspend fun children(parent: String, name: String? = null): List<DriveEntry> {
        val q = buildString {
            append("'").append(quote(parent)).append("' in parents and trashed = false")
            if (name != null) append(" and name = '").append(quote(name)).append("'")
        }
        return list(q)
    }

    suspend fun createFolder(name: String, parent: String?, properties: Map<String, String>): DriveEntry {
        val meta = metadata(name, parent, properties, DriveEntry.FOLDER_MIME, modified = null)
        return call(DriveCall.WRITE, "POST", "$base/drive/v3/files?fields=${enc(FIELDS)}", meta.toString().toRequestBody(JSON)) {
            json.decodeFromString(DriveEntry.serializer(), it)
        }
    }

    /**
     * A small file in one request: only for the vault key file, which holds
     * the master key sealed with the passphrase, never a person's file.
     */
    suspend fun createKeyFile(name: String, parent: String, sealedKey: ByteArray, properties: Map<String, String>): DriveEntry {
        val meta = metadata(name, parent, properties, "application/json", modified = null)
        val boundary = "pawvault" + System.nanoTime()
        val body = buildString {
            append("--").append(boundary).append("\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n")
            append(meta.toString()).append("\r\n--").append(boundary).append("\r\nContent-Type: application/json\r\n\r\n")
        }.toByteArray() + sealedKey + "\r\n--$boundary--".toByteArray()
        return call(
            DriveCall.WRITE,
            "POST",
            "$base/upload/drive/v3/files?uploadType=multipart&fields=${enc(FIELDS)}",
            body.toRequestBody("multipart/related; boundary=$boundary".toMediaType()),
        ) { json.decodeFromString(DriveEntry.serializer(), it) }
    }

    /** New content for the key file (another passphrase). */
    suspend fun replaceKeyFile(id: String, sealedKey: ByteArray): DriveEntry =
        call(DriveCall.WRITE, "PATCH", "$base/upload/drive/v3/files/$id?uploadType=media&fields=${enc(FIELDS)}", sealedKey.toRequestBody(JSON)) {
            json.decodeFromString(DriveEntry.serializer(), it)
        }

    suspend fun readSmall(id: String): ByteArray = callBytes("$base/drive/v3/files/$id?alt=media", range = null)

    /** Bytes [from]..[to] (inclusive) of a file. */
    suspend fun readRange(id: String, from: Long, to: Long): ByteArray =
        callBytes("$base/drive/v3/files/$id?alt=media", range = from..to)

    /**
     * The file into [out], from [from] until [until] (exclusive; null: its
     * end); [progress] gets the bytes so far, counted from 0 of the file.
     * A try cut off goes on from the byte it reached, so nothing is written
     * twice.
     */
    suspend fun download(id: String, out: OutputStream, from: Long = 0, until: Long? = null, progress: (Long) -> Unit = {}) {
        var done = from
        /** A cut after real progress starts the count of tries again: a long download may be cut many times. */
        retrying(DriveCall.DOWNLOAD, position = { done }) {
            if (until != null && done >= until) return@retrying
            limits.checkDownload()
            withContext(Dispatchers.IO) {
                val token = auth.token()
                val request = Request.Builder().url("$base/drive/v3/files/$id?alt=media")
                    .header("Authorization", "Bearer $token")
                    .apply {
                        if (until != null) header("Range", "bytes=$done-${until - 1}")
                        else if (done > 0) header("Range", "bytes=$done-")
                    }
                    .build()
                client.newCall(request).executeCancellable { response ->
                    check(response, token)
                    if ((done > 0 || until != null) && response.code != 206) throw DriveHttpException(response.code, null, "range not honoured")
                    val buffer = ByteArray(1 shl 16)
                    response.body.byteStream().use { input ->
                        while (true) {
                            val want = if (until == null) buffer.size else minOf(buffer.size.toLong(), until - done).toInt()
                            if (want <= 0) break
                            coroutineContext.ensureActive()
                            val n = input.read(buffer, 0, want)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            limits.downloaded(n.toLong())
                            done += n
                            progress(done)
                        }
                    }
                    if (until != null && done < until) throw DriveHttpException(0, null, "download cut short")
                }
            }
        }
    }

    suspend fun trash(id: String) {
        call(DriveCall.WRITE, "PATCH", "$base/drive/v3/files/$id?fields=id", """{"trashed":true}""".toRequestBody(JSON)) { }
    }

    /** Sets (or, with a null value, removes) private properties of [id]. */
    suspend fun setProperties(id: String, properties: Map<String, String?>): DriveEntry {
        val body = buildJsonObject {
            putJsonObject("appProperties") { properties.forEach { (k, v) -> put(k, v?.let(::JsonPrimitive) ?: JsonNull) } }
        }.toString().toRequestBody(JSON)
        return call(DriveCall.WRITE, "PATCH", "$base/drive/v3/files/$id?fields=${enc(FIELDS)}", body) { text ->
            json.decodeFromString(DriveEntry.serializer(), text)
        }
    }

    /**
     * File ids made ahead ([count] at most 1000): a file created with its own
     * id is made at most once, however often the request is sent again.
     */
    suspend fun generateIds(count: Int): List<String> =
        call(DriveCall.READ, "GET", "$base/drive/v3/files/generateIds?count=$count&space=drive&type=files") { body ->
            json.decodeFromString(GeneratedIds.serializer(), body).ids
        }

    /** The file [id], or null when there is none (yet). */
    suspend fun existing(id: String): DriveEntry? = try {
        get(id)
    } catch (missing: DriveHttpException) {
        if (missing.code == 404) null else throw missing
    }

    /**
     * A small file in one request (metadata and content together), encrypted
     * as it is sent. With [id], a request repeated after a lost answer finds
     * the file made the first time instead of making a second one.
     */
    suspend fun uploadSmall(
        upload: SealedUpload,
        name: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        id: String?,
        sent: (Long) -> Unit = {},
    ): DriveEntry {
        val meta = metadata(name, parent, properties, OCTET, modified, id).toString()
        var tried = false
        return retrying(DriveCall.WRITE) {
            if (tried && id != null) existing(id)?.let { return@retrying it }
            tried = true
            withContext(Dispatchers.IO) {
                val token = auth.token()
                val boundary = "pv" + System.nanoTime()
                val request = Request.Builder()
                    .url("$base/upload/drive/v3/files?uploadType=multipart&fields=${enc(FIELDS)}")
                    .header("Authorization", "Bearer $token")
                    .post(SealedMultipart(meta, boundary, upload, sent))
                    .build()
                uploads.newCall(request).executeCancellable { response ->
                    if (!response.isSuccessful) {
                        val failure = failureOf(response, token)
                        if (id != null && failure is DriveHttpException && failure.code in 400..499 && failure.mayBeTaken()) {
                            /** Most likely "this id is taken": made by an earlier try whose answer was lost. */
                            existing(id)?.let { return@executeCancellable it }
                        }
                        throw failure
                    }
                    json.decodeFromString(DriveEntry.serializer(), response.body.string())
                }
            }
        }
    }

    /** A 4xx that may mean "the id is taken", not a limit. */
    private fun DriveHttpException.mayBeTaken(): Boolean = !rateLimited && !storageFull && !dailyLimit && !shapeLimit

    /** Starts a resumable upload of [upload]; returns the session address. */
    suspend fun startUpload(
        upload: SealedUpload,
        name: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        id: String? = null,
    ): String {
        val meta = metadata(name, parent, properties, OCTET, modified, id)
        return retrying(DriveCall.WRITE) {
            withContext(Dispatchers.IO) {
                val token = auth.token()
                val request = Request.Builder()
                    .url("$base/upload/drive/v3/files?uploadType=resumable&fields=${enc(FIELDS)}")
                    .header("Authorization", "Bearer $token")
                    .header("X-Upload-Content-Type", OCTET)
                    .header("X-Upload-Content-Length", upload.length.toString())
                    .post(meta.toString().toRequestBody(JSON))
                    .build()
                uploads.newCall(request).executeCancellable { response ->
                    check(response, token)
                    response.header("Location") ?: throw DriveHttpException(response.code, null, "no upload session")
                }
            }
        }
    }

    /** Where Drive stands with [session]. */
    suspend fun uploadStatus(session: String, upload: SealedUpload): UploadState =
        retrying(DriveCall.UPLOAD) { putOnce(session, upload, null, 0, {}) }

    /**
     * Sends the rest of [upload] to [session], from [from] (or from what Drive
     * says it has, when null), in one request of at most [chunk] bytes at a
     * time (a multiple of 256 KiB, as Drive asks): by default all that is
     * left, so the stream never stops for an answer in the middle. A cut-off
     * request asks Drive how far it got and goes on from there. [position]
     * gets the bytes sent so far.
     *
     * As Drive asks: after "too fast" the upload goes on from where it was,
     * after a pause; after any other 4xx it must start again
     * ([UploadState.Expired]).
     */
    suspend fun sendResumable(
        session: String,
        upload: SealedUpload,
        from: Long?,
        position: (Long) -> Unit = {},
        chunk: Long = Long.MAX_VALUE,
    ): UploadState {
        var state: UploadState = if (from == null) uploadStatus(session, upload) else UploadState.Partial(from)
        var failures = 0
        var limited = 0
        var renewed = false
        val step = (chunk / MIN_CHUNK).coerceAtLeast(1) * MIN_CHUNK
        while (state is UploadState.Partial) {
            val at = state.received
            position(at)
            if (at >= upload.length && upload.length > 0) {
                /** Everything is there but Drive did not say it is done: ask again. */
                if (++failures > MAX_RETRIES) throw DriveHttpException(0, null, "upload not finished by Drive")
                pause(backoff(failures - 1))
                state = uploadStatus(session, upload)
                continue
            }
            state = try {
                limits.acquire(DriveCall.UPLOAD)
                /** All that is left by default; at + step would overflow then. */
                val until = if (step >= upload.length - at) upload.length else at + step
                val next = withContext(Dispatchers.IO) { putOnce(session, upload, at, until, position) }
                if (next is UploadState.Partial && next.received > at) failures = 0
                limited = 0
                /** A token that worked: the next expiry, hours later, may be renewed again. */
                renewed = false
                next
            } catch (_: TokenRenewed) {
                if (renewed) throw DriveAuthException("Drive refused the renewed token")
                renewed = true
                uploadStatus(session, upload)
            } catch (error: IOException) {
                /** A stop cancels the call, which reads as a lost connection: it must stay a stop. */
                currentCoroutineContext().ensureActive()
                if (error is DriveAuthException || error is DriveLimitReached) throw error
                if (error is DriveHttpException) {
                    if (error.rateLimited) {
                        if (++limited > RATE_RETRIES) throw error
                        slowDown(limited - 1, error)
                        state = uploadStatus(session, upload)
                        continue
                    }
                    if (error.storageFull || error.dailyLimit || error.shapeLimit) throw error
                    if (error.code in 400..499) return UploadState.Expired
                    if (!error.retryable) throw error
                }
                if (++failures > MAX_RETRIES) {
                    throw error as? DriveHttpException ?: DriveHttpException(0, null, error.javaClass.simpleName + ": " + error.message)
                }
                pause(backoff(failures - 1))
                uploadStatus(session, upload)
            }
        }
        return state
    }

    /**
     * One PUT to the session: bytes [from] until [until] of [upload], or no
     * bytes and only the question how far it got when [from] is null.
     */
    private suspend fun putOnce(session: String, upload: SealedUpload, from: Long?, until: Long, position: (Long) -> Unit): UploadState {
        val token = auth.token()
        val total = upload.length
        val builder = Request.Builder().url(session).header("Authorization", "Bearer $token")
        if (from == null || total == 0L) {
            builder.header("Content-Range", "bytes */$total").put(ByteArray(0).toRequestBody(null))
        } else {
            val body = SealedRange(upload, from, until, position)
            builder.header("Content-Range", "bytes $from-${until - 1}/$total").put(body)
        }
        return withContext(Dispatchers.IO) {
            uploads.newCall(builder.build()).executeCancellable { response ->
                when (response.code) {
                    200, 201 -> UploadState.Done(json.decodeFromString(DriveEntry.serializer(), response.body.string()))
                    308 -> {
                        val range = response.header("Range")
                        val received = range?.substringAfter("-")?.toLongOrNull()?.plus(1) ?: 0L
                        UploadState.Partial(received)
                    }
                    404, 410 -> UploadState.Expired
                    else -> {
                        check(response, token)
                        throw DriveHttpException(response.code, null, "upload ${response.code}")
                    }
                }
            }
        }
    }

    private fun metadata(name: String, parent: String?, properties: Map<String, String>, mime: String, modified: Long?, id: String? = null): JsonObject =
        buildJsonObject {
            if (id != null) put("id", id)
            put("name", name)
            put("mimeType", mime)
            if (parent != null) putJsonArray("parents") { add(JsonPrimitive(parent)) }
            if (properties.isNotEmpty()) putJsonObject("appProperties") { properties.forEach { (k, v) -> put(k, v) } }
            if (modified != null && modified > 0) put("modifiedTime", DriveEntry.formatTime(modified))
        }

    private suspend fun <T> call(kind: DriveCall, method: String, url: String, body: RequestBody? = null, parse: (String) -> T): T = retrying(kind) {
        withContext(Dispatchers.IO) {
            val token = auth.token()
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
                .method(method, body ?: if (method == "GET") null else ByteArray(0).toRequestBody(null))
                .build()
            client.newCall(request).executeCancellable { response ->
                check(response, token)
                parse(response.body.string())
            }
        }
    }

    private suspend fun callBytes(url: String, range: LongRange?): ByteArray = retrying(DriveCall.DOWNLOAD) {
        limits.checkDownload()
        withContext(Dispatchers.IO) {
            val token = auth.token()
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
                .apply { if (range != null) header("Range", "bytes=${range.first}-${range.last}") }
                .build()
            client.newCall(request).executeCancellable { response ->
                check(response, token)
                /**
                 * A range Drive ignored would read the whole file into memory.
                 * A whole small file (the range from 0 runs past its end) may
                 * come as a plain 200 and is taken.
                 */
                if (range != null && response.code != 206) {
                    val length = response.body.contentLength()
                    val whole = range.first == 0L && length in 0..(range.last + 1)
                    if (!whole) throw DriveHttpException(response.code, null, "range not honoured")
                }
                response.body.bytes().also { limits.downloaded(it.size.toLong()) }
            }
        }
    }

    /** A 401 renews the token and is tried again; other errors become [DriveHttpException]. */
    private suspend fun check(response: Response, token: String) {
        if (!response.isSuccessful) throw failureOf(response, token)
    }

    private suspend fun failureOf(response: Response, token: String): IOException {
        val text = runCatching { response.body.string() }.getOrDefault("")
        val reason = Regex(""""reason"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
        if (response.code == 401) {
            auth.invalidate(token)
            return TokenRenewed()
        }
        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()?.times(1_000)
        return DriveHttpException(response.code, reason, "Drive ${response.code} ${reason.orEmpty()}".trim(), retryAfter)
    }

    private class TokenRenewed : IOException("token renewed")

    /** Google's pause before try [attempt] + 1: 2^attempt seconds and up to a second more, at most 64 seconds. */
    private fun backoff(attempt: Int): Long = DriveLimits.backoff(attempt, random.nextLong(0, 1_001))

    /** Drive said "too fast": every request waits (as long as Drive asked, if longer), and the pace drops. */
    private suspend fun slowDown(attempt: Int, error: DriveHttpException) {
        val wait = maxOf(backoff(attempt), error.retryAfterMs ?: 0).coerceAtMost(DriveLimits.MAX_BACKOFF_MS * 2)
        limits.throttled(wait)
        pause(wait)
    }

    /**
     * Waits for [kind]'s turn and runs [block]; tries again after "too fast"
     * (up to [RATE_RETRIES] times, a minute or two in all) and after a busy
     * answer or a lost connection (up to [MAX_RETRIES] times).
     */
    private suspend fun <T> retrying(kind: DriveCall, position: () -> Long = { 0L }, block: suspend () -> T): T {
        var attempt = 0
        var limited = 0
        var renewed = false
        /** How far the work had got at the last reset of [attempt], and at the last token renewal. */
        var mark = position()
        var renewedAt = 0L
        val progressed = { position().let { now -> (now > mark).also { mark = now } } }
        while (true) {
            limits.acquire(kind)
            try {
                return block()
            } catch (_: TokenRenewed) {
                /** A long download that got bytes since the last renewal may meet a second expiry. */
                if (renewed && position() <= renewedAt) throw DriveAuthException("Drive refused the renewed token")
                renewed = true
                renewedAt = position()
            } catch (error: DriveHttpException) {
                if (error.rateLimited) {
                    if (limited >= RATE_RETRIES) throw error
                    slowDown(limited, error)
                    limited++
                    continue
                }
                if (progressed()) attempt = 0
                if (!error.retryable || attempt >= MAX_RETRIES) throw error
                pause(backoff(attempt))
                attempt++
            } catch (error: DriveAuthException) {
                throw error
            } catch (error: DriveLimitReached) {
                throw error
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (progressed()) attempt = 0
                if (attempt >= MAX_RETRIES) throw DriveHttpException(0, null, error.javaClass.simpleName + ": " + error.message)
                pause(backoff(attempt))
                attempt++
            }
        }
    }

    /**
     * [Call.execute], cancelled together with the coroutine: a stopped upload
     * or download ends at once instead of streaming to its end, so a stopped
     * pass, the stall watch and a cancelled prefetch really stop.
     */
    private suspend fun <T> Call.executeCancellable(block: suspend (Response) -> T): T = coroutineScope {
        val call = this@executeCancellable
        val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { block(it) }
        } finally {
            watcher.cancel()
        }
    }

    /**
     * Bytes [from] until [until] of an upload, encrypted while OkHttp writes
     * them; [position] gets how far it is. Written again from the start if
     * OkHttp has to send it once more.
     */
    private class SealedRange(
        private val upload: SealedUpload,
        private val from: Long,
        private val until: Long,
        private val position: (Long) -> Unit,
    ) : RequestBody() {
        override fun contentType() = OCTET.toMediaType()
        override fun contentLength() = until - from
        /** Never sent again by OkHttp on its own: after a cut, Drive is asked how far it got first. */
        override fun isOneShot() = true
        /** Encrypting as it goes, at background priority: the phone's other work (a game) goes first ([DeviceLoad]). */
        override fun writeTo(sink: BufferedSink): Unit = DeviceLoad.lowPriority {
            var at = from
            upload.writeRange(from, until, sink.outputStream()) { n ->
                at += n
                position(at)
            }
        }
    }

    /** Metadata and the whole encrypted file in one multipart/related body. */
    private class SealedMultipart(
        meta: String,
        boundary: String,
        private val upload: SealedUpload,
        private val sent: (Long) -> Unit,
    ) : RequestBody() {
        private val type = "multipart/related; boundary=$boundary".toMediaType()
        private val before = (
            "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
                "--$boundary\r\nContent-Type: $OCTET\r\n\r\n"
            ).toByteArray()
        private val after = "\r\n--$boundary--\r\n".toByteArray()

        override fun contentType() = type
        override fun contentLength() = before.size + upload.length + after.size
        /** Sent again only by [uploadSmall], which first looks whether the file was made. */
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink): Unit = DeviceLoad.lowPriority {
            sink.write(before)
            var done = 0L
            upload.writeRange(0, upload.length, sink.outputStream()) { n ->
                done += n
                sent(done)
            }
            sink.write(after)
            Unit
        }
    }

    companion object {
        const val FIELDS = "id,name,mimeType,parents,size,modifiedTime,createdTime,appProperties"
        const val OCTET = "application/octet-stream"
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        /** A request that is not the last must hold a multiple of 256 KiB (Drive's rule). */
        private const val MIN_CHUNK = 256L * 1024
        /** Idle upload connections kept for the next file. */
        private const val UPLOAD_CONNECTIONS = 16
        private const val MAX_RETRIES = 5
        /** Tries after "too fast": with Google's pauses (1, 2, 4 … 32 s and up to a second more) about a minute and a half. */
        private const val RATE_RETRIES = 6

        fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

        /** For a value inside '…' in a Drive query. */
        fun quote(text: String): String = text.replace("\\", "\\\\").replace("'", "\\'")
    }
}
