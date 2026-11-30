package su.afk.kemonos.pawchive

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import su.afk.kemonos.pawchive.drive.DocType
import su.afk.kemonos.pawchive.drive.DriveAnswer
import su.afk.kemonos.pawchive.drive.DriveApi
import su.afk.kemonos.pawchive.drive.DriveExpander
import su.afk.kemonos.pawchive.drive.DriveExpansion
import su.afk.kemonos.pawchive.drive.DriveFileInfo
import su.afk.kemonos.pawchive.drive.DriveHosts
import su.afk.kemonos.pawchive.drive.DriveRef
import su.afk.kemonos.pawchive.drive.DriveToken
import su.afk.kemonos.pawchive.drive.DriveTokenSource
import su.afk.kemonos.pawchive.drive.DriveWeb
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.Collections

/**
 * Drive without and with an account, against a local server that answers the
 * way Google did when checked by hand (2026-11-30): `confirm=t` downloads with
 * a byte range, a virus-scan form, a redirect to the sign-in page for a
 * private file, 401 for a private folder, 404 for a deleted one.
 */
class DriveWebTest {

    private lateinit var server: HttpServer
    private lateinit var hosts: DriveHosts
    private val seen = Collections.synchronizedList(mutableListOf<String>())
    private val authSeen = Collections.synchronizedList(mutableListOf<String?>())
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> runCatching { handle(exchange) }.onFailure { it.printStackTrace() } }
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        hosts = DriveHosts(drive = "$base/drive", usercontent = "$base/uc", docs = "$base/docs", api = "$base/api")
    }

    @After
    fun tearDown() = server.stop(0)

    private fun web() = DriveWeb(client, "test-agent", pace = {}, hosts = hosts)
    private fun api() = DriveApi(client, "test-agent", pace = {}, hosts = hosts)

    // ---- the fake Google ----

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val query = exchange.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        seen += path + (exchange.requestURI.rawQuery?.let { "?$it" } ?: "")
        authSeen += exchange.requestHeaders.getFirst("Authorization")
        when {
            path == "/uc/download" -> download(exchange, query)
            path == "/drive/embeddedfolderview" -> folder(exchange, query["id"].orEmpty())
            path.startsWith("/drive/file/d/") -> html(exchange, 200, "<html><head><title>busy file.zip - Google Drive</title></head></html>")
            path.startsWith("/docs/document/d/") && path.endsWith("/export") ->
                binary(exchange, "application/pdf", "attachment; filename=\"Story.pdf\"", 4_000)
            path.startsWith("/api/drive/v3/files") -> apiCall(exchange, path, query)
            else -> empty(exchange, 404)
        }
    }

    private fun download(exchange: HttpExchange, query: Map<String, String>) {
        when (query["id"]) {
            "public" -> binary(exchange, "application/zip", "attachment; filename=\"Work 01.zip\"; filename*=UTF-8''%E4%BD%9C%E5%93%81%2001.zip", 30_591_869)
            "warn" -> if (query["uuid"] == null) {
                html(
                    exchange, 200,
                    """<html><head><title>Google Drive - Virus scan warning</title></head><body>
                    <form id="download-form" action="${hosts.usercontent}/download" method="get">
                    <input type="submit" id="uc-download-link" value="Download anyway"/>
                    <input type="hidden" name="id" value="warn"><input type="hidden" name="export" value="download">
                    <input type="hidden" name="confirm" value="t"><input type="hidden" name="uuid" value="u-123">
                    </form></body></html>""",
                )
            } else {
                binary(exchange, "application/octet-stream", "attachment; filename=\"big.npz\"", 498_881_336)
            }
            "private" -> {
                exchange.responseHeaders.add("Location", "https://accounts.google.com/ServiceLogin?service=wise&continue=x")
                empty(exchange, 302)
            }
            "limited" -> html(exchange, 200, "<html><head><title>Google Drive - Quota exceeded</title></head><body>Sorry, you can&#39;t view or download this file at this time.</body></html>")
            "busy" -> empty(exchange, 429)
            /** As Google did for a popular file on 2026-11-30: one byte yes, the whole file no. */
            "popular" -> if (exchange.requestHeaders.getFirst("Range") == "bytes=0-0") {
                binary(exchange, "application/zip", "attachment; filename=\"popular.zip\"", 75_764_133)
            } else {
                html(exchange, 200, "<html><head><title>Google Drive - Quota exceeded</title></head><body>Too many users have viewed or downloaded this file recently.</body></html>")
            }
            "emptyfile" -> html(exchange, 416, "<html><head><title>Error 416</title></head></html>")
            "htmlfile" -> {
                exchange.responseHeaders.add("Content-Disposition", "attachment; filename=\"saved page.html\"")
                exchange.responseHeaders.add("Content-Range", "bytes 0-0/120")
                html(exchange, 206, "<")
            }
            else -> html(exchange, 404, "<html><head><title>Error 404 (Not Found)!!1</title></head></html>")
        }
    }

    private fun folder(exchange: HttpExchange, id: String) {
        when (id) {
            "ROOT" -> html(exchange, 200, folderPage(
                "Test Folder &amp; Co",
                entry("SUB", "https://drive.google.com/drive/folders/SUB0000000000", "Chapter 1"),
                entry("FILEID", "https://drive.google.com/file/d/FILEID0000000000/view?usp=drive_web&amp;resourcekey=0-rk", "cover.png"),
                entry("DOCID", "https://docs.google.com/document/d/DOCID00000000000/edit?usp=drive_web", "Story &#39;one&#39;"),
                entry("FORM", "https://docs.google.com/forms/d/FORM000000000000/viewform", "Survey"),
                entry("GONE", "https://drive.google.com/drive/folders/GONE000000000000", "Old"),
            ))
            "SUB0000000000" -> html(exchange, 200, folderPage(
                "Chapter 1",
                entry("P1", "https://drive.google.com/file/d/PAGE100000000000/view", "page.png"),
                entry("P2", "https://drive.google.com/file/d/PAGE200000000000/view", "page.png"),
                entry("DEEP", "https://drive.google.com/drive/folders/DEEP000000000000", "Deep"),
            ))
            "DEEP000000000000" -> html(exchange, 200, folderPage("Deep", entry("X", "https://drive.google.com/file/d/XFILE00000000000/view", "x.txt")))
            "EMPTY" -> html(exchange, 200, folderPage("Nothing here"))
            "SLASH" -> html(exchange, 200, folderPage("Part 1/2", entry("S1", "https://drive.google.com/file/d/SLASHFILE0000000/view", "a/b.png")))
            "PRIVATE" -> html(exchange, 401, "<html><head><title></title></head></html>")
            else -> html(exchange, 404, "<html><head><title>Error 404 (Not Found)!!1</title></head></html>")
        }
    }

    private fun apiCall(exchange: HttpExchange, path: String, query: Map<String, String>) {
        val auth = exchange.requestHeaders.getFirst("Authorization")
        if (auth == "Bearer expired") return json(exchange, 401, """{"error":{"code":401,"message":"Invalid Credentials"}}""")
        if (auth != "Bearer good") return json(exchange, 403, """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}""")
        if (path == "/api/drive/v3/files") {
            val parent = Regex("""'([^']+)' in parents""").find(query["q"].orEmpty())?.groupValues?.get(1)
            return when (parent) {
                "AROOT" -> if (query["pageToken"] == null) {
                    json(exchange, 200, """{"nextPageToken":"p2","files":[
                        {"id":"AFILE","name":"a.png","mimeType":"image/png","size":"10"},
                        {"id":"ASUB","name":"SUB","mimeType":"application/vnd.google-apps.folder"}]}""")
                } else {
                    json(exchange, 200, """{"files":[
                        {"id":"ADOC","name":"Notes","mimeType":"application/vnd.google-apps.document"},
                        {"id":"ALINK","name":"link.png","mimeType":"application/vnd.google-apps.shortcut","shortcutDetails":{"targetId":"ATARGET","targetMimeType":"image/png"}},
                        {"id":"AFORM","name":"Survey","mimeType":"application/vnd.google-apps.form"}]}""")
                }
                "ASUB" -> json(exchange, 200, """{"files":[{"id":"BFILE","name":"b.png","mimeType":"image/png","size":"5"}]}""")
                else -> json(exchange, 404, """{"error":{"code":404}}""")
            }
        }
        when (path.removePrefix("/api/drive/v3/files/")) {
            "AROOT" -> json(exchange, 200, """{"id":"AROOT","name":"Root","mimeType":"application/vnd.google-apps.folder"}""")
            "ATARGET" -> json(exchange, 200, """{"id":"ATARGET","name":"target.png","mimeType":"image/png","size":"7"}""")
            "AONE" -> json(exchange, 200, """{"id":"AONE","name":"single.zip","mimeType":"application/zip","size":"7","resourceKey":"0-r"}""")
            "AQUOTA" -> json(exchange, 403, """{"error":{"errors":[{"domain":"usageLimits","reason":"downloadQuotaExceeded"}]}}""")
            else -> json(exchange, 404, """{"error":{"code":404,"message":"File not found"}}""")
        }
    }

    private fun folderPage(title: String, vararg entries: String) =
        """<!DOCTYPE html><html><head><title>$title</title></head><body class="flip-embedded"><div id="flip-contents" class="flip-contents flip-list-view"><div class="flip-entries">${entries.joinToString("")}</div></div></body></html>"""

    private fun entry(id: String, href: String, title: String) =
        """<div class="flip-entry" id="entry-$id" tabindex="0" role="link"><div class="flip-entry-info"><a href="$href" target="_blank"><div class="flip-entry-icon"></div><div class="flip-entry-title">$title</div></a></div><div class="flip-entry-last-modified"><div>Nov 28</div></div></div>"""

    private fun binary(exchange: HttpExchange, type: String, disposition: String, total: Long) {
        exchange.responseHeaders.add("Content-Type", type)
        exchange.responseHeaders.add("Content-Disposition", disposition)
        exchange.responseHeaders.add("Content-Range", "bytes 0-0/$total")
        exchange.sendResponseHeaders(206, 1)
        exchange.responseBody.write(byteArrayOf(0x50))
        exchange.close()
    }

    private fun html(exchange: HttpExchange, code: Int, body: String) = text(exchange, code, "text/html; charset=utf-8", body)
    private fun json(exchange: HttpExchange, code: Int, body: String) = text(exchange, code, "application/json; charset=UTF-8", body)

    private fun text(exchange: HttpExchange, code: Int, type: String, body: String) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", type)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.write(bytes)
        exchange.close()
    }

    private fun empty(exchange: HttpExchange, code: Int) {
        exchange.sendResponseHeaders(code, -1)
        exchange.close()
    }

    // ---- without an account ----

    @Test
    fun `a public file gives its name and size from one byte`() = runBlocking {
        val answer = web().probeFile(DriveRef.File("public"))

        assertEquals(DriveAnswer.Ok(DriveFileInfo(name = "作品 01.zip", size = 30_591_869)), answer)
        assertTrue("asks for one byte with confirm=t", seen.single().contains("confirm=t"))
    }

    @Test
    fun `the virus scan page is passed through its own form`() = runBlocking {
        val answer = web().probeFile(DriveRef.File("warn"))

        assertEquals(DriveAnswer.Ok(DriveFileInfo(name = "big.npz", size = 498_881_336)), answer)
        assertTrue(seen.last().contains("uuid=u-123"))
    }

    @Test
    fun `private, deleted, limited and busy files say so`() = runBlocking {
        assertEquals(DriveAnswer.NeedsAccount, web().probeFile(DriveRef.File("private")))
        assertEquals(DriveAnswer.Gone, web().probeFile(DriveRef.File("deleted")))
        assertEquals(DriveAnswer.Limited, web().probeFile(DriveRef.File("limited")))
        assertEquals(DriveAnswer.Busy(429), web().probeFile(DriveRef.File("busy")))
    }

    @Test
    fun `a folder page lists folders, files and documents with their keys`() = runBlocking {
        val page = (web().listFolder(DriveRef.Folder("ROOT")) as DriveAnswer.Ok).value

        assertEquals("Test Folder & Co", page.title)
        assertEquals(
            listOf(
                DriveRef.Folder("SUB0000000000"),
                DriveRef.File("FILEID0000000000", "0-rk"),
                DriveRef.Doc(DocType.DOCUMENT, "DOCID00000000000"),
                DriveRef.Folder("GONE000000000000"),
            ),
            page.entries.map { it.ref },
        )
        assertEquals("Story 'one'", page.entries[2].name)
        assertEquals(DriveAnswer.NeedsAccount, web().listFolder(DriveRef.Folder("PRIVATE")))
        assertEquals(DriveAnswer.Gone, web().listFolder(DriveRef.Folder("NOPE")))
        assertEquals(0, (web().listFolder(DriveRef.Folder("EMPTY")) as DriveAnswer.Ok).value.entries.size)
    }

    @Test
    fun `a public folder becomes its files, in its own folders, with names that do not clash`() = runBlocking {
        val result = DriveExpander(web(), api(), tokens = null).expand(DriveRef.Folder("ROOT"), account = null)

        result as DriveExpansion.Files
        assertEquals(
            listOf(
                "Test Folder & Co/cover.png" to "gdrive://file/FILEID0000000000?rk=0-rk",
                "Test Folder & Co/Story 'one'.pdf" to "gdrive://doc/document/DOCID00000000000",
                "Test Folder & Co/Chapter 1/page.png" to "gdrive://file/PAGE100000000000",
                "Test Folder & Co/Chapter 1/page (2).png" to "gdrive://file/PAGE200000000000",
                "Test Folder & Co/Chapter 1/Deep/x.txt" to "gdrive://file/XFILE00000000000",
            ),
            result.jobs.map { it.path to it.uri.encode() },
        )
    }

    @Test
    fun `a file whose download limit is used up is still listed under its own name, and counted`() = runBlocking {
        val result = DriveExpander(web(), api(), tokens = null).expand(DriveRef.File("limited"), account = null)

        result as DriveExpansion.Files
        assertEquals("busy file.zip", result.jobs.single().path)
        assertEquals(1, result.limited)
    }

    @Test
    fun `the limit is seen although one byte of the file would still come`() = runBlocking {
        assertEquals(DriveAnswer.Limited, web().probeFile(DriveRef.File("popular")))
    }

    @Test
    fun `an html file sent as an attachment is a file`() = runBlocking {
        assertEquals(DriveAnswer.Ok(DriveFileInfo(name = "saved page.html", size = 120L)), web().probeFile(DriveRef.File("htmlfile")))
    }

    @Test
    fun `a slash in a folder or file name does not make a folder`() = runBlocking {
        val result = DriveExpander(web(), api(), tokens = null).expand(DriveRef.Folder("SLASH"), account = null)

        result as DriveExpansion.Files
        assertEquals("Part 1_2/a_b.png", result.jobs.single().path)
    }

    @Test
    fun `an empty file has no first byte, and takes its name from its page`() = runBlocking {
        assertEquals(DriveAnswer.Ok(DriveFileInfo(name = null, size = 0L)), web().probeFile(DriveRef.File("emptyfile")))
        val result = DriveExpander(web(), api(), tokens = null).expand(DriveRef.File("emptyfile"), account = null)

        result as DriveExpansion.Files
        assertEquals("busy file.zip", result.jobs.single().path)
    }

    @Test
    fun `an open-link of a folder is tried as a file, then as a folder`() = runBlocking {
        val result = DriveExpander(web(), api(), tokens = null).expand(DriveRef.Either("EMPTY"), account = null)

        assertEquals(DriveExpansion.Files(emptyList()), result)
    }

    // ---- with an account ----

    private class Tokens(vararg answers: DriveToken) : DriveTokenSource {
        val queue = ArrayDeque(answers.toList())
        val invalidated = mutableListOf<String>()
        override suspend fun token(account: String): DriveToken = queue.removeFirstOrNull() ?: DriveToken.Ready("good")
        override suspend fun invalidate(token: String) {
            invalidated += token
        }
    }

    @Test
    fun `with an account a folder is read through the API, all pages, shortcuts and documents included`() = runBlocking {
        val result = DriveExpander(web(), api(), Tokens()).expand(DriveRef.Folder("AROOT"), account = "me@example.com")

        result as DriveExpansion.Files
        assertEquals(
            listOf(
                "Root/a.png" to "gdrive://file/AFILE?acct=me%40example.com",
                "Root/link.png" to "gdrive://file/ATARGET?acct=me%40example.com",
                "Root/Notes.pdf" to "gdrive://doc/document/ADOC?acct=me%40example.com",
                "Root/SUB/b.png" to "gdrive://file/BFILE?acct=me%40example.com",
            ),
            result.jobs.map { it.path to it.uri.encode() },
        )
        assertTrue("every API call carries the token", authSeen.all { it == "Bearer good" })
    }

    @Test
    fun `an expired token is dropped and asked for again, once`() = runBlocking {
        val tokens = Tokens(DriveToken.Ready("expired"))
        val result = DriveExpander(web(), api(), tokens).expand(DriveRef.File("AONE"), account = "me@example.com")

        assertEquals(listOf("expired"), tokens.invalidated)
        result as DriveExpansion.Files
        assertEquals("single.zip" to "gdrive://file/AONE?rk=0-r&acct=me%40example.com", result.jobs.single().let { it.path to it.uri.encode() })
    }

    @Test
    fun `an account without access, one to confirm and a quota say so`() = runBlocking {
        assertEquals(DriveExpansion.NoAccess, DriveExpander(web(), api(), Tokens()).expand(DriveRef.File("NOPE"), "me@example.com"))
        assertEquals(DriveExpansion.NeedsConfirm, DriveExpander(web(), api(), Tokens(DriveToken.NeedsConfirm)).expand(DriveRef.File("AONE"), "me@example.com"))
        assertEquals(DriveExpansion.NoAccess, DriveExpander(web(), api(), Tokens(DriveToken.NotOnDevice)).expand(DriveRef.File("AONE"), "me@example.com"))
        assertTrue(DriveExpander(web(), api(), tokens = null).expand(DriveRef.File("AONE"), "me@example.com") is DriveExpansion.Unavailable)
        assertTrue(DriveExpander(web(), api(), Tokens()).expand(DriveRef.File("AQUOTA"), "me@example.com") is DriveExpansion.Failed)
    }

    @Test
    fun `api errors are read from their reason`() {
        assertEquals(DriveAnswer.Limited, DriveApi.errorAnswer(403, """{"error":{"errors":[{"reason":"downloadQuotaExceeded"}]}}"""))
        assertEquals(DriveAnswer.Busy(403), DriveApi.errorAnswer(403, """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}"""))
        assertEquals(DriveAnswer.NoAccess, DriveApi.errorAnswer(403, """{"error":{"errors":[{"reason":"forbidden"}]}}"""))
        assertEquals(DriveAnswer.TokenExpired, DriveApi.errorAnswer(401, "{}"))
        assertEquals(DriveAnswer.NoAccess, DriveApi.errorAnswer(404, "{}"))
    }

    @Test
    fun `file names come from the header, the UTF-8 one first`() {
        assertEquals("作品.zip", DriveWeb.fileNameOf("attachment; filename=\"_.zip\"; filename*=UTF-8''%E4%BD%9C%E5%93%81.zip"))
        assertEquals("Sample Work 03.zip", DriveWeb.fileNameOf("attachment; filename=\"Sample Work 03.zip\""))
        assertEquals("plain.txt", DriveWeb.fileNameOf("attachment; filename=plain.txt"))
        assertEquals(null, DriveWeb.fileNameOf(null))
    }
}
