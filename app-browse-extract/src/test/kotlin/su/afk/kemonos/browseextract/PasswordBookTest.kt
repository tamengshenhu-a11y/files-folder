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
