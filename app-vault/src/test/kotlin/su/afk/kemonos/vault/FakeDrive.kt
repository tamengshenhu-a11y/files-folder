package su.afk.kemonos.vault

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

/**
 * Drive's upload API as far as the vault uses it, on this machine: ids made
 * ahead, files made in one request or through a resumable session, the
 * status of a session, and a file by id. Each answer waits [latencyMs]
 * (the round trip to Drive and its work), and faults can be asked for.
 */
class FakeDrive(private val latencyMs: Long) : AutoCloseable {
    class Stored(val id: String, val meta: JsonObject, val content: ByteArray)
    private class Session(val meta: JsonObject, val length: Long) {
        val received = ByteArrayOutputStream()
        @Volatile var done: Stored? = null
    }

    val files = ConcurrentHashMap<String, Stored>()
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

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val query = exchange.requestURI.rawQuery.orEmpty()
        Thread.sleep(latencyMs)
        when {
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
                val id = meta["id"]?.jsonPrimitive?.content ?: ("made" + nextId.incrementAndGet())
                if (files.containsKey(id)) {
                    reply(exchange, 409, """{"error":{"code":409,"errors":[{"reason":"duplicate"}]}}""")
                    return
                }
                val stored = Stored(id, meta, content)
                files[id] = stored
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
