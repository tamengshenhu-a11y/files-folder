package su.afk.kemonos.vault.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import su.afk.kemonos.vault.crypto.SealedPlan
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
private data class DrivePage(val files: List<DriveEntry> = emptyList(), val nextPageToken: String? = null)

/** Access tokens for the vault account (Drive scope `drive.file`). */
interface DriveAuth {
    /** Throws [DriveAuthException] when there is no token to be had without the person. */
    suspend fun token(): String

    suspend fun invalidate(token: String)
}

class DriveAuthException(message: String, val needsScreen: Boolean = false) : IOException(message)

/** Drive answered with an error. [code] 0: no answer (network). */
class DriveHttpException(val code: Int, val reason: String?, message: String) : IOException(message) {
    val retryable: Boolean
        get() = code == 0 || code == 408 || code == 429 || code >= 500 ||
            reason == "rateLimitExceeded" || reason == "userRateLimitExceeded" || reason == "backendError"
}

/**
 * A file to upload, in the vault format: the only thing [VaultDriveApi]
 * sends as file content. Its bytes are made by its [SealedPlan] as they are
 * sent (header, sealed meta, then each segment encrypted from the plain
 * file), so nothing plain can go up and no encrypted copy is kept on the
 * phone. Made only by [of], which checks the plain file is the one planned.
 */
class EncryptedUpload private constructor(val plan: SealedPlan, private val plain: File) {
    val length: Long get() = plan.cipherSize

    /** Writes encrypted bytes [from] until [until] (exclusive); [sent] gets each part's length. */
    fun writeRange(from: Long, until: Long, output: OutputStream, sent: (Int) -> Unit = {}) {
        RandomAccessFile(plain, "r").use { raf -> plan.writeRange(raf, from, until, output, sent) }
    }

    companion object {
        fun of(plan: SealedPlan, plain: File): EncryptedUpload {
            if (!plain.isFile || plain.length() != plan.plainSize) throw IOException("not the file that was planned")
            return EncryptedUpload(plan, plain)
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
 * else in the person's Drive. Busy answers (429, 5xx, rate limits) are retried
 * with a growing pause; an expired token is renewed once.
 */
class VaultDriveApi(
    client: OkHttpClient,
    private val auth: DriveAuth,
    private val base: String = "https://www.googleapis.com",
    private val pause: suspend (Long) -> Unit = { delay(it) },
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

    suspend fun get(id: String): DriveEntry = call("GET", "$base/drive/v3/files/$id?fields=${enc(FIELDS)}") { body ->
        json.decodeFromString(DriveEntry.serializer(), body)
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
            val page = call("GET", url) { json.decodeFromString(DrivePage.serializer(), it) }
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
        return call("POST", "$base/drive/v3/files?fields=${enc(FIELDS)}", meta.toString().toRequestBody(JSON)) {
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
            "POST",
            "$base/upload/drive/v3/files?uploadType=multipart&fields=${enc(FIELDS)}",
            body.toRequestBody("multipart/related; boundary=$boundary".toMediaType()),
        ) { json.decodeFromString(DriveEntry.serializer(), it) }
    }

    /** New content for the key file (another passphrase). */
    suspend fun replaceKeyFile(id: String, sealedKey: ByteArray): DriveEntry =
        call("PATCH", "$base/upload/drive/v3/files/$id?uploadType=media&fields=${enc(FIELDS)}", sealedKey.toRequestBody(JSON)) {
            json.decodeFromString(DriveEntry.serializer(), it)
        }

    suspend fun readSmall(id: String): ByteArray = callBytes("$base/drive/v3/files/$id?alt=media", range = null)

    /** Bytes [from]..[to] (inclusive) of a file. */
    suspend fun readRange(id: String, from: Long, to: Long): ByteArray =
        callBytes("$base/drive/v3/files/$id?alt=media", range = from..to)

    /** The whole file into [out]; [progress] gets the bytes so far. Starts at [from] (to finish a cut-off copy). */
    suspend fun download(id: String, out: OutputStream, from: Long = 0, progress: (Long) -> Unit = {}) {
        retrying {
            withContext(Dispatchers.IO) {
                val token = auth.token()
                val request = Request.Builder().url("$base/drive/v3/files/$id?alt=media")
                    .header("Authorization", "Bearer $token")
                    .apply { if (from > 0) header("Range", "bytes=$from-") }
                    .build()
                client.newCall(request).execute().use { response ->
                    check(response, token)
                    if (from > 0 && response.code != 206) throw DriveHttpException(response.code, null, "range not honoured")
                    var done = from
                    val buffer = ByteArray(1 shl 16)
                    response.body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            progress(done)
                        }
                    }
                }
            }
        }
    }

    suspend fun trash(id: String) {
        call("PATCH", "$base/drive/v3/files/$id?fields=id", """{"trashed":true}""".toRequestBody(JSON)) { }
    }

    /**
     * File ids made ahead ([count] at most 1000): a file created with its own
     * id is made at most once, however often the request is sent again.
     */
    suspend fun generateIds(count: Int): List<String> =
        call("GET", "$base/drive/v3/files/generateIds?count=$count&space=drive&type=files") { body ->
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
        upload: EncryptedUpload,
        name: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        id: String?,
        sent: (Long) -> Unit = {},
    ): DriveEntry {
        val meta = metadata(name, parent, properties, OCTET, modified, id).toString()
        var tried = false
        return retrying {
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
                uploads.newCall(request).execute().use { response ->
                    if (!response.isSuccessful && id != null && response.code in 400..499 && response.code != 401 && response.code != 429) {
                        /** Most likely "this id is taken": made by an earlier try whose answer was lost. */
                        existing(id)?.let { return@withContext it }
                    }
                    check(response, token)
                    json.decodeFromString(DriveEntry.serializer(), response.body.string())
                }
            }
        }
    }

    /** Starts a resumable upload of [upload]; returns the session address. */
    suspend fun startUpload(
        upload: EncryptedUpload,
        name: String,
        parent: String,
        properties: Map<String, String>,
        modified: Long?,
        id: String? = null,
    ): String {
        val meta = metadata(name, parent, properties, OCTET, modified, id)
        return retrying {
            withContext(Dispatchers.IO) {
                val token = auth.token()
                val request = Request.Builder()
                    .url("$base/upload/drive/v3/files?uploadType=resumable&fields=${enc(FIELDS)}")
                    .header("Authorization", "Bearer $token")
                    .header("X-Upload-Content-Type", OCTET)
                    .header("X-Upload-Content-Length", upload.length.toString())
                    .post(meta.toString().toRequestBody(JSON))
                    .build()
                uploads.newCall(request).execute().use { response ->
                    check(response, token)
                    response.header("Location") ?: throw DriveHttpException(response.code, null, "no upload session")
                }
            }
        }
    }

    /** Where Drive stands with [session]. */
    suspend fun uploadStatus(session: String, upload: EncryptedUpload): UploadState = retrying { putOnce(session, upload, null, 0, {}) }

    /**
     * Sends the rest of [upload] to [session], from [from] (or from what Drive
     * says it has, when null), in one request of at most [chunk] bytes at a
     * time: by default all that is left, so the stream never stops for an
     * answer in the middle. A cut-off request asks Drive how far it got and
     * goes on from there. [position] gets the bytes sent so far.
     */
    suspend fun sendResumable(
        session: String,
        upload: EncryptedUpload,
        from: Long?,
        position: (Long) -> Unit = {},
        chunk: Long = Long.MAX_VALUE,
    ): UploadState {
        var state: UploadState = if (from == null) uploadStatus(session, upload) else UploadState.Partial(from)
        var failures = 0
        var renewed = false
        while (state is UploadState.Partial) {
            val at = state.received
            position(at)
            if (at >= upload.length && upload.length > 0) {
                /** Everything is there but Drive did not say it is done: ask again. */
                if (++failures > MAX_RETRIES) throw DriveHttpException(0, null, "upload not finished by Drive")
                pause(BACKOFF_MS shl minOf(failures - 1, 5))
                state = uploadStatus(session, upload)
                continue
            }
            state = try {
                val step = chunk.coerceAtLeast(MIN_CHUNK)
                /** All that is left by default; at + step would overflow then. */
                val until = if (step >= upload.length - at) upload.length else at + step
                val next = withContext(Dispatchers.IO) { putOnce(session, upload, at, until, position) }
                if (next is UploadState.Partial && next.received > at) failures = 0
                next
            } catch (_: TokenRenewed) {
                if (renewed) throw DriveAuthException("Drive refused the renewed token")
                renewed = true
                uploadStatus(session, upload)
            } catch (error: IOException) {
                if (error is DriveAuthException) throw error
                if (error is DriveHttpException && !error.retryable) throw error
                if (++failures > MAX_RETRIES) {
                    throw error as? DriveHttpException ?: DriveHttpException(0, null, error.javaClass.simpleName + ": " + error.message)
                }
                pause(BACKOFF_MS shl minOf(failures - 1, 5))
                uploadStatus(session, upload)
            }
        }
        return state
    }

    /**
     * One PUT to the session: bytes [from] until [until] of [upload], or no
     * bytes and only the question how far it got when [from] is null.
     */
    private suspend fun putOnce(session: String, upload: EncryptedUpload, from: Long?, until: Long, position: (Long) -> Unit): UploadState {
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
            uploads.newCall(builder.build()).execute().use { response ->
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

    private suspend fun <T> call(method: String, url: String, body: RequestBody? = null, parse: (String) -> T): T = retrying {
        withContext(Dispatchers.IO) {
            val token = auth.token()
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
                .method(method, body ?: if (method == "GET") null else ByteArray(0).toRequestBody(null))
                .build()
            client.newCall(request).execute().use { response ->
                check(response, token)
                parse(response.body.string())
            }
        }
    }

    private suspend fun callBytes(url: String, range: LongRange?): ByteArray = retrying {
        withContext(Dispatchers.IO) {
            val token = auth.token()
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
                .apply { if (range != null) header("Range", "bytes=${range.first}-${range.last}") }
                .build()
            client.newCall(request).execute().use { response ->
                check(response, token)
                response.body.bytes()
            }
        }
    }

    /** A 401 renews the token and is tried again; other errors become [DriveHttpException]. */
    private suspend fun check(response: Response, token: String) {
        if (response.isSuccessful) return
        val text = runCatching { response.body.string() }.getOrDefault("")
        val reason = Regex(""""reason"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
        if (response.code == 401) {
            auth.invalidate(token)
            throw TokenRenewed()
        }
        throw DriveHttpException(response.code, reason, "Drive ${response.code} ${reason.orEmpty()}".trim())
    }

    private class TokenRenewed : IOException("token renewed")

    private suspend fun <T> retrying(block: suspend () -> T): T {
        var attempt = 0
        var renewed = false
        while (true) {
            try {
                return block()
            } catch (_: TokenRenewed) {
                if (renewed) throw DriveAuthException("Drive refused the renewed token")
                renewed = true
            } catch (error: DriveHttpException) {
                if (!error.retryable || attempt >= MAX_RETRIES) throw error
                pause(BACKOFF_MS shl attempt)
                attempt++
            } catch (error: DriveAuthException) {
                throw error
            } catch (error: IOException) {
                if (attempt >= MAX_RETRIES) throw DriveHttpException(0, null, error.javaClass.simpleName + ": " + error.message)
                pause(BACKOFF_MS shl attempt)
                attempt++
            }
        }
    }

    /**
     * Bytes [from] until [until] of an upload, encrypted while OkHttp writes
     * them; [position] gets how far it is. Written again from the start if
     * OkHttp has to send it once more.
     */
    private class SealedRange(
        private val upload: EncryptedUpload,
        private val from: Long,
        private val until: Long,
        private val position: (Long) -> Unit,
    ) : RequestBody() {
        override fun contentType() = OCTET.toMediaType()
        override fun contentLength() = until - from
        /** Never sent again by OkHttp on its own: after a cut, Drive is asked how far it got first. */
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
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
        private val upload: EncryptedUpload,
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
        override fun writeTo(sink: BufferedSink) {
            sink.write(before)
            var done = 0L
            upload.writeRange(0, upload.length, sink.outputStream()) { n ->
                done += n
                sent(done)
            }
            sink.write(after)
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
        private const val BACKOFF_MS = 1_000L

        fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

        /** For a value inside '…' in a Drive query. */
        fun quote(text: String): String = text.replace("\\", "\\\\").replace("'", "\\'")
    }
}
