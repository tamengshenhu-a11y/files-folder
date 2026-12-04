package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.FileDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.pawchive.download.FileIdentity
import su.afk.kemonos.pawchive.download.PawFileLedger
import su.afk.kemonos.pawchive.posts.creatorFileKeys
import java.io.File

/** Forgetting one creator's download records, and only theirs. */
class ForgetRecordsTest {

    @get:Rule
    val dir = TemporaryFolder()

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)
    private val hashC = "c".repeat(64)
    private val other = "d".repeat(64)

    private fun url(hash: String, ext: String = "png") = "https://n1.example/data/aa/bb/$hash.$ext?f=x.$ext"

    private val posts = listOf(
        PostDomain.default().copy(
            id = "1", service = "fanbox", userId = "u",
            file = FileDomain(name = "cover.png", path = "/aa/bb/$hashA.png"),
            attachments = listOf(
                AttachmentDomain(server = null, path = "/aa/bb/$hashA.png", name = "cover.png"),
                AttachmentDomain(server = null, path = "/aa/bb/$hashB.zip", name = "pack.zip"),
            ),
        ),
        PostDomain.default().copy(
            id = "2", service = "fanbox", userId = "u",
            attachments = listOf(AttachmentDomain(server = null, path = "/aa/bb/$hashC.txt", name = "notes.txt")),
        ),
    )

    @Test
    fun keysCoverEveryFileOfEveryPostAndTheirDriveFiles() {
        val keys = creatorFileKeys(posts) { post -> if (post.id == "2") setOf("g:file/abc") else emptySet() }
        assertEquals(setOf("h:$hashA", "h:$hashB", "h:$hashC", "g:file/abc"), keys)
    }

    @Test
    fun onlyTheGivenKeysAreForgottenAndTheRestStaysOnDisk() {
        val file = File(dir.root, "paw-downloaded.txt")
        val ledger = PawFileLedger(file)
        listOf(url(hashA), url(hashB, "zip"), url(other)).forEach(ledger::record)
        assertEquals(3, ledger.size())

        val keys = creatorFileKeys(posts) { emptySet() }
        assertEquals(2, ledger.countOf(keys))
        assertEquals(2, ledger.forget(keys))

        assertFalse(ledger.contains(url(hashA)))
        assertFalse(ledger.contains(url(hashB, "zip")))
        assertTrue(ledger.contains(url(other)))
        assertEquals(1, ledger.count.value)
        /** A file forgotten can be claimed (queued) again. */
        assertTrue(ledger.claim(url(hashA)))

        /** What another start of the app reads: the other creator's record only. */
        val reread = PawFileLedger(file)
        assertEquals(1, reread.size())
        assertTrue(reread.containsKey(FileIdentity.keyOf(url(other))!!))
        assertFalse(File(dir.root, "paw-downloaded.txt.tmp").exists())

        /** Recording goes on after a forget, appended to the rewritten list. */
        reread.record(url(hashC, "txt"))
        assertEquals(2, PawFileLedger(file).size())
    }

    @Test
    fun forgettingWhatIsNotRecordedChangesNothing() {
        val file = File(dir.root, "paw-downloaded.txt")
        val ledger = PawFileLedger(file)
        ledger.record(url(other))
        val before = file.readText()
        assertEquals(0, ledger.forget(setOf("h:$hashA")))
        assertEquals(before, file.readText())
        assertEquals(0, PawFileLedger(File(dir.root, "none.txt")).forget(setOf("h:$hashA")))
    }

    @Test
    fun forgettingEverythingOfTheOnlyCreatorLeavesAnEmptyList() {
        val file = File(dir.root, "paw-downloaded.txt")
        val ledger = PawFileLedger(file)
        ledger.record(url(hashA))
        assertEquals(1, ledger.forget(setOf("h:$hashA")))
        assertEquals(0, PawFileLedger(file).size())
    }
}
