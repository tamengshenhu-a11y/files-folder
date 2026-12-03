package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.browseextract.extract.ExtractedLedger
import su.afk.kemonos.browseextract.extract.PasswordBook
import su.afk.kemonos.browseextract.extract.TextStore
import su.afk.kemonos.browseextract.files.RootLayout
import su.afk.kemonos.preferences.ui.DownloadFolderMode
import java.io.File

class PasswordBookTest {

    private class MemoryStore : TextStore {
        var text: String? = null
        override fun read() = text
        override fun write(text: String) {
            this.text = text
        }
    }

    @Test
    fun `passwords are kept per creator, the last one that worked first`() {
        var now = 0L
        val store = MemoryStore()
        val book = PasswordBook(store) { now }

        now = 1; book.remember("hamu", "aaa")
        now = 2; book.remember("hamu", "bbb")
        now = 3; book.remember("other", "zzz")
        now = 4; book.remember("hamu", "aaa")

        assertEquals(listOf("aaa", "bbb"), book.passwordsFor("hamu"))
        assertEquals(listOf("zzz"), book.passwordsFor("other"))
        assertEquals(2, book.book.value.getValue("hamu").first().uses)
        assertEquals(emptyList<String>(), book.passwordsFor(null))

        val reopened = PasswordBook(store)
        assertEquals(listOf("aaa", "bbb"), reopened.passwordsFor("hamu"))
    }

    @Test
    fun `hand-added passwords go last and forgetting the last one drops the creator`() {
        val book = PasswordBook(MemoryStore())
        book.remember("c", "used")
        book.add("c", "  typed  ")
        book.add("c", "used")
        assertEquals(listOf("used", "typed"), book.passwordsFor("c"))

        book.forget("c", "used")
        book.forget("c", "typed")
        assertNull(book.book.value["c"])
    }

    @Test
    fun `blank input is ignored`() {
        val book = PasswordBook(MemoryStore())
        book.remember("c", "   ")
        book.remember("", "x")
        assertEquals(emptyMap<String, Any>(), book.book.value)
    }

    @Test
    fun `a creator name pasted with line breaks is repaired and merged when the book is read`() {
        /** The shape found on the S26 on 2026-11-30, with made-up names and passwords. */
        val store = MemoryStore().apply {
            text = """
                {"creators": {
                  "sample\n\n11": [{"password": "longsecretword", "lastUsedMs": 10, "uses": 0}, {"password": "pass2026", "lastUsedMs": 11, "uses": 0}],
                  "sample": [{"password": "pass2026", "lastUsedMs": 30, "uses": 2}, {"password": "longsecretword", "lastUsedMs": 20}]
                }}
            """.trimIndent()
        }

        val book = PasswordBook(store)

        assertEquals(setOf("sample"), book.book.value.keys)
        assertEquals(listOf("pass2026", "longsecretword"), book.passwordsFor("sample"))
        assertEquals(2, book.book.value.getValue("sample").first { it.password == "pass2026" }.uses)
        assertEquals(30, book.book.value.getValue("sample").first { it.password == "pass2026" }.lastUsedMs)
        /** Written back repaired: the next start reads the same. */
        assertEquals(book.book.value, PasswordBook(store).book.value)
    }

    @Test
    fun `passwords filed only under the broken name reach the creator`() {
        val store = MemoryStore().apply {
            text = """{"creators": {"sample\n\n11": [{"password": "longsecretword", "lastUsedMs": 10, "uses": 0}]}}"""
        }

        assertEquals(listOf("longsecretword"), PasswordBook(store).passwordsFor("sample"))
    }

    @Test
    fun `a pasted name and password keep their first line only`() {
        val book = PasswordBook(MemoryStore())
        book.add("sample\n\n11", "pass2026\n")
        book.add("  sample  ", " other pass ")

        assertEquals(setOf("sample"), book.book.value.keys)
        assertEquals(listOf("pass2026", "other pass"), book.passwordsFor("sample"))
    }

    @Test
    fun `a creator is found however its name is written`() {
        val book = PasswordBook(MemoryStore())
        book.add("Ｓａｍｐｌｅ Works", "pw1")

        assertEquals(listOf("pw1"), book.passwordsFor("sampleworks"))
        assertEquals(listOf("pw1"), book.passwordsFor("SAMPLE WORKS"))
        book.remember("sample works", "pw2")
        assertEquals("one entry, under the name the book already had", 1, book.book.value.size)
        assertEquals(listOf("pw2", "pw1"), book.passwordsFor("Ｓａｍｐｌｅ Works"))
    }

    @Test
    fun `the rest of the book is tried last, the most used first`() {
        val book = PasswordBook(MemoryStore())
        book.remember("a", "often"); book.remember("a", "often"); book.remember("a", "often")
        book.remember("b", "once")
        book.add("c", "never")

        val order = PasswordBook.candidates(
            typed = listOf("typed"),
            own = book.passwordsFor("unknown"),
            fromTexts = listOf("fromPost", "once"),
            others = book.allPasswords(),
        )

        assertEquals(listOf("typed", "fromPost", "once", "often", "never"), order)
    }

    @Test
    fun `other creators' passwords are capped`() {
        val others = (1..100).map { "p$it" }
        val order = PasswordBook.candidates(emptyList(), listOf("own"), emptyList(), others)
        assertEquals(1 + PasswordBook.MAX_OTHERS, order.size)
        assertEquals("own", order.first())
    }

    @Test
    fun `broken storage starts empty instead of crashing`() {
        val store = MemoryStore().apply { text = "{not json" }
        assertEquals(emptyMap<String, Any>(), PasswordBook(store).book.value)
    }

    @Test
    fun `ledger treats a re-downloaded archive of another size as not done`() {
        val ledger = ExtractedLedger(MemoryStore()) { 0 }
        ledger.record("/r/a.zip", 100, "/r/a", 3)
        assertEquals(true, ledger.isDone("/r/a.zip", 100))
        assertEquals(false, ledger.isDone("/r/a.zip", 101))

        ledger.prune { false }
        assertEquals(false, ledger.isDone("/r/a.zip", 100))
    }

    @Test
    fun `ledger follows a folder moved to the top of storage`() {
        val ledger = ExtractedLedger(MemoryStore()) { 0 }
        ledger.record("/s/KemonosPawchive/hamu/1/a.zip", 10, "/s/KemonosPawchive/hamu/1/a", 2)
        ledger.record("/s/elsewhere/b.zip", 5, "/s/elsewhere/b", 1)

        ledger.rebase("/s/KemonosPawchive", "/s")

        assertEquals(true, ledger.isDone("/s/hamu/1/a.zip", 10))
        assertEquals("/s/hamu/1/a", ledger.records.value.getValue("/s/hamu/1/a.zip").target)
        assertEquals(true, ledger.isDone("/s/elsewhere/b.zip", 5))
        assertEquals(false, ledger.isDone("/s/KemonosPawchive/hamu/1/a.zip", 10))
    }

    @Test
    fun `creator folder follows the download layout`() {
        val root = File("/storage/emulated/0/KemonosPawchive")
        val byCreator = RootLayout(root, RootLayout.creatorDepth(DownloadFolderMode.CREATOR_POST_ID, false))
        assertEquals("hamu", byCreator.creatorOf(File(root, "hamu/123/a.zip")))
        assertNull("a file right under the root has no creator", byCreator.creatorOf(File(root, "a.zip")))
        assertNull("outside the root", byCreator.creatorOf(File("/storage/emulated/0/Download/hamu/a.zip")))

        val withService = RootLayout(root, RootLayout.creatorDepth(DownloadFolderMode.CREATOR, true))
        assertEquals("hamu", withService.creatorOf(File(root, "fanbox/hamu/a.zip")))

        val noCreator = RootLayout(root, RootLayout.creatorDepth(DownloadFolderMode.POST_ID, false))
        assertNull(noCreator.creatorOf(File(root, "123/a.zip")))

        assertEquals(emptyList<String>(), byCreator.segmentsUnderRoot(root))
        assertNull(byCreator.segmentsUnderRoot(File("/storage/emulated/0/KemonosPawchiveX/a")))
    }
}
