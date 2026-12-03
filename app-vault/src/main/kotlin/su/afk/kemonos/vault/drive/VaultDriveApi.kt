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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import su.afk.kemonos.vault.crypto.VaultFormat
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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
 * A file that is certainly in the vault format, the only thing [VaultDriveApi]
 * uploads as file content. Made only by [of], which checks the header and
 * that the length is exactly what the header says: a plain file cannot pass
 * by mistake.
 */
class EncryptedUpload private constructor(val file: File, val length: Long) {
    companion object {
        fun of(file: File): EncryptedUpload {
            val head = ByteArray(VaultFormat.HEADER_SIZE)
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < head.size) throw IOException("not encrypted: too short")
                raf.readFully(head)
            }
            val header = VaultFormat.Header.parse(head)
            val length = file.length()
            if (header.cipherSize != length) throw IOException("not a complete encrypted file")
            return EncryptedUpload(file, length)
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

    /** Starts a resumable upload of [upload]; returns the session address. */
    suspend fun startUpload(upload: EncryptedUpload, name: String, parent: String, properties: Map<String, String>, modified: Long?): String {
        val meta = metadata(name, parent, properties, OCTET, modified)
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
                client.newCall(request).execute().use { response ->
                    check(response, token)
                    response.header("Location") ?: throw DriveHttpException(response.code, null, "no upload session")
                }
            }
        }
    }

    suspend fun uploadStatus(session: String, upload: EncryptedUpload): UploadState = putToSession(session, upload, null)

    /** Sends bytes [from] until [CHUNK] later (or the end). */
    suspend fun uploadChunk(session: String, upload: EncryptedUpload, from: Long): UploadState = putToSession(session, upload, from)

    private suspend fun putToSession(session: String, upload: EncryptedUpload, from: Long?): UploadState = retrying {
        withContext(Dispatchers.IO) {
            val token = auth.token()
            val total = upload.length
            val builder = Request.Builder().url(session).header("Authorization", "Bearer $token")
            if (from == null) {
                builder.header("Content-Range", "bytes */$total").put(ByteArray(0).toRequestBody(null))
            } else {
                val end = minOf(total, from + CHUNK) - 1
                if (total == 0L) {
                    builder.header("Content-Range", "bytes */0").put(ByteArray(0).toRequestBody(null))
                } else {
                    builder.header("Content-Range", "bytes $from-$end/$total").put(FileRange(upload.file, from, end - from + 1))
                }
            }
            client.newCall(builder.build()).execute().use { response ->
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

    private fun metadata(name: String, parent: String?, properties: Map<String, String>, mime: String, modified: Long?): JsonObject =
        buildJsonObject {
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

    private class FileRange(private val file: File, private val from: Long, private val length: Long) : RequestBody() {
        override fun contentType() = OCTET.toMediaType()
        override fun contentLength() = length
        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(from)
                val buffer = ByteArray(1 shl 16)
                var left = length
                while (left > 0) {
                    val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n < 0) throw IOException("file shrank during upload")
                    sink.write(buffer, 0, n)
                    left -= n
                }
            }
        }
    }

    companion object {
        const val FIELDS = "id,name,mimeType,parents,size,modifiedTime,createdTime,appProperties"
        const val OCTET = "application/octet-stream"
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        /** Drive wants multiples of 256 KiB. */
        const val CHUNK = 8L * 1024 * 1024
        private const val MAX_RETRIES = 5
        private const val BACKOFF_MS = 1_000L

        fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

        /** For a value inside '…' in a Drive query. */
        fun quote(text: String): String = text.replace("\\", "\\\\").replace("'", "\\'")
    }
}
