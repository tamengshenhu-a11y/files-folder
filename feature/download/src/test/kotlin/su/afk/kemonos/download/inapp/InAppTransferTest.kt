package su.afk.kemonos.download.inapp

import android.app.DownloadManager
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class InAppTransferTest {

    private lateinit var server: HttpServer
    private lateinit var dir: File
    private val body = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val requests = Collections.synchronizedList(mutableListOf<Seen>())
    private val busyLeft = AtomicInteger(0)
    @Volatile private var shortRetryAfter = false
    private val cutOnce = AtomicInteger(0)

    private data class Seen(val path: String, val range: String?, val userAgent: String?, val encoding: String?)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("inapp").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val range = exchange.requestHeaders.getFirst("Range")
        requests += Seen(path, range, exchange.requestHeaders.getFirst("User-Agent"), exchange.requestHeaders.getFirst("Accept-Encoding"))
        when (path) {
            "/gone" -> {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
            }
            "/busy" -> if (busyLeft.getAndDecrement() > 0) {
                exchange.responseHeaders.add("Retry-After", if (shortRetryAfter) "10" else "42")
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
            } else {
                serve(exchange, range)
            }
            "/cut" -> if (cutOnce.getAndIncrement() == 0) {
                /** Обещает всё, отдаёт треть и закрывает. */
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body, 0, body.size / 3)
                exchange.responseBody.flush()
                exchange.close()
            } else {
                serve(exchange, range)
            }
            "/norange" -> serve(exchange, null)
            "/stall" -> {
                /** Promises the file, sends a little, then says nothing: a connection gone quiet. */
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body, 0, 1000)
                exchange.responseBody.flush()
                Thread.sleep(8_000)
                exchange.close()
            }
            else -> serve(exchange, range)
        }
    }

    private fun serve(exchange: HttpExchange, range: String?) {
        val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull()
        if (start != null && start >= body.size) {
            exchange.responseHeaders.add("Content-Range", "bytes */${body.size}")
            exchange.sendResponseHeaders(416, -1)
            exchange.close()
            return
        }
        if (start != null) {
            val rest = body.copyOfRange(start.toInt(), body.size)
            exchange.responseHeaders.add("Content-Range", "bytes $start-${body.size - 1}/${body.size}")
            exchange.sendResponseHeaders(206, rest.size.toLong())
            exchange.responseBody.use { it.write(rest) }
        } else {
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
    }

    private val sleeps = Collections.synchronizedList(mutableListOf<Long>())
    private val turns = AtomicInteger(0)
    private val states = Collections.synchronizedList(mutableListOf<TransferState>())

    private fun transfer(network: NetworkState = NetworkState.READY) = InAppTransfer(
        client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).retryOnConnectionFailure(false).build(),
        userAgent = "Kemonos/test (Android; personal archiver)",
        waitTurn = { turns.incrementAndGet() },
        network = { network },
        sleep = { sleeps += it },
    )

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    private fun run(path: String, turnTaken: Boolean = true, into: File = File(dir, "a/b/file.bin")): TransferOutcome =
        runBlocking { transfer().run(url(path), into, wifiOnly = false, turnTaken = turnTaken) { states += it } }

    @Test
    fun `downloads the whole file under its name, with its own user agent and no compression`() {
        val outcome = run("/plain")
        val done = outcome as TransferOutcome.Done
        assertEquals(File(dir, "a/b/file.bin"), done.file)
        assertArrayEquals(body, done.file.readBytes())
        assertFalse(File(dir, "a/b/file.bin.part").exists())
        assertEquals(1, requests.size)
        assertEquals("Kemonos/test (Android; personal archiver)", requests[0].userAgent)
        assertEquals("identity", requests[0].encoding)
        assertEquals(null, requests[0].range)
        /** Первый запрос уже выстоял очередь у постановки — своей не ждёт. */
        assertEquals(0, turns.get())
        assertTrue(states.any { it.status == DownloadManager.STATUS_RUNNING && it.totalBytes == body.size.toLong() })
    }

    @Test
    fun `stopping a download that hangs in a read ends it at once, not after the read timeout`() {
        val transfer = InAppTransfer(
            client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(false).build(),
            userAgent = "ua",
            waitTurn = {},
            network = { NetworkState.READY },
            sleep = {},
        )
        val took = runBlocking {
            val job = launch(Dispatchers.IO) {
                transfer.run(url("/stall"), File(dir, "stall.bin"), wifiOnly = false, turnTaken = true) { states += it }
            }
            /** Until the first bytes are in: it is now blocked in a read. */
            while (states.none { it.status == DownloadManager.STATUS_RUNNING }) kotlinx.coroutines.delay(20)
            kotlinx.coroutines.delay(300)
            val started = System.nanoTime()
            job.cancelAndJoin()
            (System.nanoTime() - started) / 1_000_000
        }
        assertTrue("stopping took $took ms", took < 2_000)
    }

    @Test
    fun `continues an interrupted file from where it stopped`() {
        val target = File(dir, "a/b/file.bin")
        target.parentFile!!.mkdirs()
        File(target.path + ".part").writeBytes(body.copyOfRange(0, 120_000))
        val done = run("/plain", turnTaken = false) as TransferOutcome.Done
        assertArrayEquals(body, done.file.readBytes())
        assertEquals("bytes=120000-", requests.single().range)
        /** Продолженная загрузка встаёт в очередь к серверу сама. */
        assertEquals(1, turns.get())
    }

    @Test
    fun `waits as long as the server asks on 503, then retries paced`() {
        busyLeft.set(2)
        val done = run("/busy") as TransferOutcome.Done
        assertArrayEquals(body, done.file.readBytes())
        assertEquals(3, requests.size)
        assertEquals(listOf(42_000L, 42_000L), sleeps)
        /** Повторы — тоже запросы к серверу: каждый ждёт очереди. */
        assertEquals(2, turns.get())
        assertTrue(states.any { it.status == DownloadManager.STATUS_PAUSED && it.reason == DownloadManager.PAUSED_WAITING_TO_RETRY })
    }

    @Test
    fun `a short Retry-After that keeps coming back is waited out longer each time`() {
        busyLeft.set(4)
        shortRetryAfter = true
        val done = run("/busy") as TransferOutcome.Done
        assertArrayEquals(body, done.file.readBytes())
        /** "Retry after 10 s" four times: 10, 20, 40, 80 s. */
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L), sleeps)
    }

    @Test
    fun `gives up on a server that stays busy`() {
        busyLeft.set(100)
        val failed = run("/busy") as TransferOutcome.Failed
        assertEquals(503, failed.reason)
        assertEquals(InAppTransfer.MAX_SERVER_RETRIES + 1, requests.size)
    }

    @Test
    fun `a missing file fails with the server's code, once`() {
        val failed = run("/gone") as TransferOutcome.Failed
        assertEquals(404, failed.reason)
        assertEquals(1, requests.size)
    }

    @Test
    fun `a cut connection is resumed with a range request`() {
        val done = run("/cut") as TransferOutcome.Done
        assertArrayEquals(body, done.file.readBytes())
        assertEquals(2, requests.size)
        val resumedFrom = requests[1].range?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0L
        assertTrue("resumed from $resumedFrom", resumedFrom > 0)
        assertTrue(states.any { it.status == DownloadManager.STATUS_PAUSED && it.reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK })
    }

    @Test
    fun `a server that ignores the range starts the file over`() {
        val target = File(dir, "a/b/file.bin")
        target.parentFile!!.mkdirs()
        File(target.path + ".part").writeBytes(ByteArray(5_000) { 7 })
        val done = run("/norange") as TransferOutcome.Done
        assertArrayEquals(body, done.file.readBytes())
    }

    @Test
    fun `a part already complete is finished without downloading again`() {
        val target = File(dir, "a/b/file.bin")
        target.parentFile!!.mkdirs()
        File(target.path + ".part").writeBytes(body)
        val done = run("/plain") as TransferOutcome.Done
        assertArrayEquals(body, done.file.readBytes())
        assertEquals("bytes=${body.size}-", requests.single().range)
    }

    @Test
    fun `a taken name gets a numbered one, like the system downloader`() {
        val target = File(dir, "a/b/file.bin")
        target.parentFile!!.mkdirs()
        target.writeBytes(byteArrayOf(1, 2, 3))
        val done = run("/plain") as TransferOutcome.Done
        assertEquals("file-1.bin", done.file.name)
        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
    }

    @Test
    fun `without the network it waits and says so`() {
        var calls = 0
        val transfer = InAppTransfer(
            client = OkHttpClient(),
            userAgent = "ua",
            waitTurn = {},
            network = { if (calls++ < 2) NetworkState.METERED else NetworkState.READY },
            sleep = { sleeps += it },
        )
        val outcome = runBlocking { transfer.run(url("/plain"), File(dir, "f.bin"), wifiOnly = true, turnTaken = true) { states += it } }
        assertTrue(outcome is TransferOutcome.Done)
        assertEquals(2, sleeps.size)
        assertTrue(states.first().let { it.status == DownloadManager.STATUS_PAUSED && it.reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI })
    }

    @Test
    fun `reads content range and retry after`() {
        assertEquals(Triple(100L, 199L, 1000L), InAppTransfer.parseContentRange("bytes 100-199/1000"))
        assertEquals(Triple(-1L, -1L, 1000L), InAppTransfer.parseContentRange("bytes */1000"))
        assertEquals(Triple(0L, 9L, -1L), InAppTransfer.parseContentRange("bytes 0-9/*"))
        assertEquals(null, InAppTransfer.parseContentRange("nonsense"))
        assertEquals(120_000L, InAppTransfer.retryAfterMs("120"))
        assertEquals(30_000L, InAppTransfer.retryAfterMs("Mon, 30 Nov 2026 05:00:30 GMT", nowMs = 1_796_014_800_000L))
        assertEquals(null, InAppTransfer.retryAfterMs(""))
    }
}
