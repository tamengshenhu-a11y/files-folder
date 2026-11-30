package su.afk.kemonos.download.inapp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import su.afk.kemonos.download.api.ResolvedSource
import su.afk.kemonos.download.api.SourceFailure
import su.afk.kemonos.download.util.sanitizeFileName
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Links resolved at transfer time (`gdrive://…`): headers, an expired token, a page instead of the file. */
class InAppTransferSourceTest {

    private lateinit var server: HttpServer
    private lateinit var dir: File
    private val body = ByteArray(50_000) { (it * 7 % 251).toByte() }
    private val auth = Collections.synchronizedList(mutableListOf<String?>())

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("inapp-source").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private val port get() = server.address.port

    private fun handle(exchange: HttpExchange) {
        val token = exchange.requestHeaders.getFirst("Authorization")
        auth += token
        when (exchange.requestURI.path) {
            "/api" -> if (token == "Bearer new") file(exchange) else empty(exchange, 401)
            "/page" -> page(exchange)
            "/private" -> {
                exchange.responseHeaders.add("Location", "http://localhost:$port/signin")
                empty(exchange, 302)
            }
            "/signin" -> page(exchange)
            "/quota" -> {
                val html = "<html><head><title>Google Drive - Quota exceeded</title></head><body>Too many users have viewed or downloaded this file recently.</body></html>".toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                exchange.sendResponseHeaders(200, html.size.toLong())
                exchange.responseBody.use { it.write(html) }
            }
            "/realhtml" -> {
                val html = "<html><body>a saved page</body></html>".toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/html")
                exchange.responseHeaders.add("Content-Disposition", "attachment; filename=\"page.html\"")
                exchange.sendResponseHeaders(200, html.size.toLong())
                exchange.responseBody.use { it.write(html) }
            }
            else -> empty(exchange, 404)
        }
    }

    private fun file(exchange: HttpExchange) {
        exchange.responseHeaders.add("Content-Type", "application/octet-stream")
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    private fun page(exchange: HttpExchange) {
        val html = "<html><head><title>Sign in</title></head></html>".toByteArray()
        exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        exchange.sendResponseHeaders(200, html.size.toLong())
        exchange.responseBody.use { it.write(html) }
    }

    private fun empty(exchange: HttpExchange, code: Int) {
        exchange.sendResponseHeaders(code, -1)
        exchange.close()
    }

    private fun transfer(resolve: suspend (String, Boolean) -> ResolvedSource) = InAppTransfer(
        client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build(),
        userAgent = "Kemonos/test",
        waitTurn = {},
        network = { NetworkState.READY },
        sleep = {},
        resolve = resolve,
    )

    private fun run(t: InAppTransfer, into: File = File(dir, "Folder/Sub/file.bin")): TransferOutcome =
        runBlocking { t.run("gdrive://file/abc", into, wifiOnly = false, turnTaken = true) {} }

    @Test
    fun `an expired token is renewed once, and the file then comes with the new one`() {
        val retries = mutableListOf<Boolean>()
        val outcome = run(
            transfer { _, retry ->
                retries += retry
                ResolvedSource.Http("http://127.0.0.1:$port/api", headers = mapOf("Authorization" to if (retry) "Bearer new" else "Bearer old"))
            },
        )

        outcome as TransferOutcome.Done
        assertArrayEquals(body, outcome.file.readBytes())
        assertEquals(listOf(false, true), retries)
        assertEquals(listOf("Bearer old", "Bearer new"), auth.toList())
    }

    @Test
    fun `a token refused twice ends the transfer`() {
        val outcome = run(transfer { _, _ -> ResolvedSource.Http("http://127.0.0.1:$port/api", headers = mapOf("Authorization" to "Bearer old")) })

        assertEquals(TransferOutcome.Failed(401), outcome)
        assertEquals(2, auth.size)
    }

    @Test
    fun `a web page instead of the file is refused and not saved`() {
        val into = File(dir, "x/page.zip")
        val outcome = run(transfer { _, _ -> ResolvedSource.Http("http://127.0.0.1:$port/page", rejectHtml = true) }, into)

        assertEquals(TransferOutcome.Failed(SourceFailure.NOT_A_FILE), outcome)
        assertFalse(into.exists())
    }

    @Test
    fun `an html file sent as an attachment is a file, not a page`() {
        val into = File(dir, "x/page.html")
        val outcome = run(transfer { _, _ -> ResolvedSource.Http("http://127.0.0.1:$port/realhtml", rejectHtml = true) }, into)

        outcome as TransferOutcome.Done
        assertEquals("<html><body>a saved page</body></html>", outcome.file.readText())
    }

    @Test
    fun `a download limit page has its own reason`() {
        val outcome = run(
            transfer { _, _ -> ResolvedSource.Http("http://127.0.0.1:$port/quota", rejectHtml = true, limitMarkers = listOf("quota exceeded")) },
        )

        assertEquals(TransferOutcome.Failed(SourceFailure.LIMITED), outcome)
    }

    @Test
    fun `a redirect to the sign-in page means an account is needed`() {
        val outcome = run(
            transfer { _, _ -> ResolvedSource.Http("http://127.0.0.1:$port/private", rejectHtml = true, signInHosts = setOf("localhost")) },
        )

        assertEquals(TransferOutcome.Failed(SourceFailure.NEEDS_ACCOUNT), outcome)
    }

    @Test
    fun `a refused link fails with its reason before any request`() {
        val outcome = run(transfer { _, _ -> ResolvedSource.Refused(SourceFailure.ACCOUNT_CONFIRM) })

        assertEquals(TransferOutcome.Failed(SourceFailure.ACCOUNT_CONFIRM), outcome)
        assertEquals(0, auth.size)
    }

    @Test
    fun `a name with folders keeps them, and cannot leave the post folder`() {
        assertEquals("Comics/Part 1/page_01.png", "Comics/Part 1/page?01.png".sanitizeFileName())
        assertEquals("a/b/c.txt", "/a/../b/./c.txt".sanitizeFileName())
        assertEquals("0012_20261130_title_01.zip", "0012_20261130_title_01.zip".sanitizeFileName())
        assertEquals("x", "..x..".sanitizeFileName())
        assertEquals(120, ("a".repeat(200) + "/b").sanitizeFileName().substringBefore('/').length)
    }
}
