package su.afk.kemonos.vault

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Drive's upload API as far as the vault uses it, on this machine: ids made
 * ahead, files made in one request or through a resumable session, the
 * status of a session, a file by id or its content, and the account's room.
 * Each answer waits [latencyMs] (the round trip to Drive and its work), and
 * faults can be asked for.
 *
 * With [limits] it also refuses as Drive does when one is passed: too many
 * writes or quota units in a window ("too fast"), the day's upload bytes,
 * the account's storage. [refusals] counts them by reason.
 */
class FakeDrive(private val latencyMs: Long, private val limits: Limits = Limits()) : AutoCloseable {
    /**
     * Drive's limits, in this test's time: at most [writesPerWindow] writes
     * (new files) in any [writeWindowMs], at most [unitsPerWindow] quota units
     * in any [unitWindowMs], [dailyBytes] uploaded (a file that starts below
     * it is taken whole), and [storageLimit] bytes stored.
     */
    data class Limits(
        val writesPerWindow: Int = Int.MAX_VALUE,
        val writeWindowMs: Long = 1_000,
        val unitsPerWindow: Int = Int.MAX_VALUE,
        val unitWindowMs: Long = 1_000,
        val dailyBytes: Long = Long.MAX_VALUE,
        val storageLimit: Long? = null,
    )

    class Stored(val id: String, val meta: JsonObject, val content: ByteArray)
    private class Session(val meta: JsonObject, val length: Long) {
        val received = ByteArrayOutputStream()
        @Volatile var done: Stored? = null
    }

    val files = ConcurrentHashMap<String, Stored>()
    val trashed = ConcurrentHashMap<String, Stored>()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val nextId = AtomicInteger(0)

    /** Every request, by kind. */
    val requests = ConcurrentHashMap<String, AtomicInteger>()
    /** The next content PUT reads this many bytes and then drops the connection. */
    @Volatile var dropPutAfter: Long = -1
    /** The next multipart create makes the file and then drops the connection (the answer is lost). */
    @Volatile var loseNextCreateAnswer = false
    /** This many requests to sessions are refused with 503 (Drive down for a while). */
    val refuseSessionRequests = AtomicInteger(0)
    /** This many requests of any kind are answered 429 "too fast" first. */
    val tooFastNext = AtomicInteger(0)
    /** The next content PUT is answered with this 4xx (0: none). */
    @Volatile var failNextPut = 0
    /** Ids whose move to the trash is refused with 403 and this reason (as Drive does for an item the app may not change). */
    val refuseTrash = ConcurrentHashMap<String, String>()

    /** An item put straight in (a folder, or a file without content), as if this app had made it. */
    fun seed(id: String, folder: Boolean = false) {
        val mime = if (folder) "application/vnd.google-apps.folder" else "application/octet-stream"
        files[id] = Stored(id, buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive(id)); put("mimeType", kotlinx.serialization.json.JsonPrimitive(mime)) }, ByteArray(0))
    }

    /** Refusals for a limit, by reason. */
    val refusals = ConcurrentHashMap<String, AtomicInteger>()
    fun refused(reason: String): Int = refusals[reason]?.get() ?: 0
    fun refusedAll(): Int = refusals.values.sumOf { it.get() }

    /** Requests let in: (time, quota units, a write). */
    private val admitted = ArrayDeque<Triple<Long, Int, Boolean>>()
    private val uploadedToday = AtomicLong(0)
    /** The most quota units and writes seen in one window. */
    @Volatile var peakUnits = 0
    @Volatile var peakWrites = 0

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 64).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange -> runCatching { handle(exchange) }.onFailure { exchange.close() } }
        start()
    }

    val base: String get() = "http://127.0.0.1:${server.address.port}"

    fun count(kind: String): Int = requests[kind]?.get() ?: 0
    fun total(): Int = requests.values.sumOf { it.get() }

    private fun hit(kind: String) {
        requests.getOrPut(kind) { AtomicInteger() }.incrementAndGet()
    }

    private fun refuse(exchange: HttpExchange, code: Int, reason: String) {
        refusals.getOrPut(reason) { AtomicInteger() }.incrementAndGet()
        exchange.requestBody.readBytes()
        reply(exchange, code, """{"error":{"code":$code,"errors":[{"reason":"$reason"}],"message":"$reason"}}""")
    }

    /** What a request costs (Drive's quota units) and whether it writes. */
    private fun costOf(method: String, path: String, query: String): Pair<Int, Boolean> = when {
        method == "PATCH" -> 50 to true
        path.startsWith("/upload/session/") -> 50 to false
        path == "/upload/drive/v3/files" -> 50 to true
        "alt=media" in query -> 200 to false
        else -> 5 to false
    }

    /** Lets a request in, or says which limit it passes. */
    private fun admit(units: Int, write: Boolean): String? = synchronized(admitted) {
        val now = System.currentTimeMillis()
        val window = maxOf(limits.writeWindowMs, limits.unitWindowMs)
        while (admitted.isNotEmpty() && admitted.first().first <= now - window) admitted.removeFirst()
        val unitsNow = admitted.filter { it.first > now - limits.unitWindowMs }.sumOf { it.second } + units
        val writesNow = admitted.count { it.third && it.first > now - limits.writeWindowMs } + if (write) 1 else 0
        when {
            write && writesNow > limits.writesPerWindow -> "rateLimitExceeded"
            unitsNow > limits.unitsPerWindow -> "userRateLimitExceeded"
            else -> {
                admitted.addLast(Triple(now, units, write))
                peakUnits = maxOf(peakUnits, unitsNow)
                if (write) peakWrites = maxOf(peakWrites, writesNow)
                null
            }
        }
    }

    private fun stored(): Long = files.values.sumOf { it.content.size.toLong() }

    /**
     * A new file of [length] bytes: refused when the day's bytes are spent
     * (Drive says "userRateLimitExceeded" then, counted here as "dailyUpload")
     * or the account is full.
     */
    private fun startRefusal(length: Long): Pair<Int, String>? = when {
        uploadedToday.get() >= limits.dailyBytes -> {
            refusals.getOrPut("dailyUpload") { AtomicInteger() }.incrementAndGet()
            403 to "userRateLimitExceeded"
        }
        limits.storageLimit != null && stored() + length > limits.storageLimit -> {
            refusals.getOrPut("storageQuotaExceeded") { AtomicInteger() }.incrementAndGet()
            403 to "storageQuotaExceeded"
        }
        else -> null
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val query = exchange.requestURI.rawQuery.orEmpty()
        Thread.sleep(latencyMs)
        if (tooFastNext.get() > 0 && tooFastNext.decrementAndGet() >= 0) return refuse(exchange, 429, "rateLimitExceeded")
        val (units, write) = costOf(exchange.requestMethod, path, query)
        admit(units, write)?.let { reason -> return refuse(exchange, if (reason == "rateLimitExceeded") 429 else 403, reason) }
        when {
            path == "/drive/v3/about" -> {
                hit("about")
                reply(exchange, 200, buildJsonObject {
                    limits.storageLimit?.let { limit ->
                        put("storageQuota", buildJsonObject {
                            put("limit", limit.toString())
                            put("usage", stored().toString())
                        })
                    }
                    put("maxUploadSize", "5497558138880")
                }.toString())
            }
            path.startsWith("/drive/v3/files/") && exchange.requestMethod == "GET" && "alt=media" in query -> {
                hit("media")
                val stored = files[path.removePrefix("/drive/v3/files/")] ?: return reply(exchange, 404, "")
                val range = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split('-')
                val from = range?.get(0)?.toInt() ?: 0
                val to = range?.get(1)?.toIntOrNull()?.coerceAtMost(stored.content.size - 1) ?: (stored.content.size - 1)
                val bytes = stored.content.copyOfRange(from, to + 1)
                exchange.sendResponseHeaders(if (range != null) 206 else 200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                exchange.close()
            }
            path.startsWith("/drive/v3/files/") && exchange.requestMethod == "PATCH" -> {
                hit("patch")
                val id = path.removePrefix("/drive/v3/files/")
                val stored = files[id] ?: return reply(exchange, 404, """{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""")
                val change = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
                if (change["trashed"]?.jsonPrimitive?.content == "true") {
                    refuseTrash[id]?.let { reason ->
                        return reply(exchange, 403, """{"error":{"code":403,"errors":[{"reason":"$reason"}],"message":"$reason"}}""")
                    }
                    files.remove(id)
                    trashed[id] = stored
                    return reply(exchange, 200, """{"id":"$id"}""")
                }
                val props = (stored.meta["appProperties"] as? JsonObject).orEmpty().toMutableMap()
                (change["appProperties"] as? JsonObject)?.forEach { (k, v) -> if (v is JsonNull) props.remove(k) else props[k] = v }
                val meta = JsonObject(stored.meta + ("appProperties" to JsonObject(props)))
                val next = Stored(id, meta, stored.content)
                files[id] = next
                reply(exchange, 200, entry(next))
            }
            path == "/drive/v3/files/generateIds" -> {
                hit("generateIds")
                val count = Regex("count=(\\d+)").find(query)!!.groupValues[1].toInt()
                val ids = List(count) { "id" + nextId.incrementAndGet() }
                reply(exchange, 200, buildJsonObject { putJsonArray("ids") { ids.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } } }.toString())
            }
            path.startsWith("/drive/v3/files/") && exchange.requestMethod == "GET" -> {
                hit("get")
                val id = path.removePrefix("/drive/v3/files/")
                val stored = files[id]
                if (stored == null) reply(exchange, 404, """{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""")
                else reply(exchange, 200, entry(stored))
            }
            path == "/upload/drive/v3/files" && "uploadType=multipart" in query -> {
                hit("multipart")
                val body = exchange.requestBody.readBytes()
                val boundary = exchange.requestHeaders.getFirst("Content-Type").substringAfter("boundary=")
                val (meta, content) = splitMultipart(body, boundary)
                startRefusal(content.size.toLong())?.let { (code, reason) ->
                    return reply(exchange, code, """{"error":{"code":$code,"errors":[{"reason":"$reason"}]}}""")
                }
                val id = meta["id"]?.jsonPrimitive?.content ?: ("made" + nextId.incrementAndGet())
                if (files.containsKey(id)) {
                    reply(exchange, 409, """{"error":{"code":409,"errors":[{"reason":"duplicate"}]}}""")
                    return
                }
                val stored = Stored(id, meta, content)
                files[id] = stored
                uploadedToday.addAndGet(content.size.toLong())
                if (loseNextCreateAnswer) {
                    loseNextCreateAnswer = false
                    exchange.close()
                    return
                }
                reply(exchange, 200, entry(stored))
            }
            path == "/upload/drive/v3/files" && "uploadType=resumable" in query -> {
                hit("start")
                val meta = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
                val length = exchange.requestHeaders.getFirst("X-Upload-Content-Length").toLong()
                startRefusal(length)?.let { (code, reason) ->
                    return reply(exchange, code, """{"error":{"code":$code,"errors":[{"reason":"$reason"}]}}""")
                }
                val key = "s" + nextId.incrementAndGet()
                sessions[key] = Session(meta, length)
                exchange.responseHeaders.add("Location", "$base/upload/session/$key")
                reply(exchange, 200, "")
            }
            path.startsWith("/upload/session/") -> {
                val session = sessions[path.removePrefix("/upload/session/")] ?: return reply(exchange, 404, "")
                if (refuseSessionRequests.get() > 0 && refuseSessionRequests.decrementAndGet() >= 0) {
                    hit("refused")
                    exchange.requestBody.readBytes()
                    return reply(exchange, 503, """{"error":{"code":503,"errors":[{"reason":"backendError"}]}}""")
                }
                val range = exchange.requestHeaders.getFirst("Content-Range")
                if (range.startsWith("bytes */")) {
                    hit("status")
                    exchange.requestBody.readBytes()
                } else {
                    hit("put")
                    if (failNextPut != 0) {
                        val code = failNextPut
                        failNextPut = 0
                        exchange.requestBody.readBytes()
                        return reply(exchange, code, """{"error":{"code":$code,"errors":[{"reason":"badRequest"}]}}""")
                    }
                    val from = range.removePrefix("bytes ").substringBefore('-').toLong()
                    synchronized(session) {
                        check(from == session.received.size().toLong()) { "PUT from $from but Drive has ${session.received.size()}" }
                    }
                    val drop = dropPutAfter
                    val input = exchange.requestBody
                    val buffer = ByteArray(64 * 1024)
                    var read = 0L
                    while (true) {
                        val want = if (drop >= 0) minOf(buffer.size.toLong(), drop - read).toInt() else buffer.size
                        if (want <= 0) break
                        val n = input.read(buffer, 0, want)
                        if (n < 0) break
                        synchronized(session) { session.received.write(buffer, 0, n) }
                        uploadedToday.addAndGet(n.toLong())
                        read += n
                    }
                    if (drop >= 0) {
                        dropPutAfter = -1
                        exchange.close()
                        return
                    }
                }
                val have = synchronized(session) { session.received.size().toLong() }
                if (have >= session.length) {
                    val stored = session.done ?: synchronized(session) {
                        session.done ?: run {
                            val id = session.meta["id"]?.jsonPrimitive?.content ?: ("made" + nextId.incrementAndGet())
                            Stored(id, session.meta, session.received.toByteArray()).also {
                                files[id] = it
                                session.done = it
                            }
                        }
                    }
                    reply(exchange, 200, entry(stored))
                } else {
                    if (have > 0) exchange.responseHeaders.add("Range", "bytes=0-${have - 1}")
                    reply(exchange, 308, "")
                }
            }
            else -> reply(exchange, 400, "unexpected ${exchange.requestMethod} $path")
        }
    }

    private fun entry(stored: Stored): String = buildJsonObject {
        put("id", stored.id)
        put("name", stored.meta["name"]?.jsonPrimitive?.content.orEmpty())
        put("mimeType", "application/octet-stream")
        putJsonArray("parents") { (stored.meta["parents"] as? JsonArray)?.forEach { add(it) } }
        put("size", stored.content.size.toString())
        put("modifiedTime", stored.meta["modifiedTime"]?.jsonPrimitive?.content ?: "2026-12-03T00:00:00.000Z")
        stored.meta["appProperties"]?.let { put("appProperties", it) }
    }.toString()

    private fun reply(exchange: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }

    private fun splitMultipart(body: ByteArray, boundary: String): Pair<JsonObject, ByteArray> {
        val blank = "\r\n\r\n".toByteArray()
        val metaStart = indexOf(body, blank, 0) + blank.size
        val metaEnd = indexOf(body, "\r\n--$boundary".toByteArray(), metaStart)
        val meta = Json.parseToJsonElement(String(body, metaStart, metaEnd - metaStart)).jsonObject
        val contentStart = indexOf(body, blank, metaEnd) + blank.size
        val contentEnd = indexOf(body, "\r\n--$boundary--".toByteArray(), contentStart)
        return meta to body.copyOfRange(contentStart, contentEnd)
    }

    private fun indexOf(data: ByteArray, what: ByteArray, from: Int): Int {
        outer@ for (i in from..data.size - what.size) {
            for (j in what.indices) if (data[i + j] != what[j]) continue@outer
            return i
        }
        error("not found")
    }

    override fun close() {
        server.stop(0)
    }
}
