package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.download.api.DownloadFailures
import su.afk.kemonos.download.api.FailureKind
import su.afk.kemonos.download.api.SourceFailure
import su.afk.kemonos.pawchive.download.FileIdentity
import su.afk.kemonos.pawchive.drive.DriveRef
import su.afk.kemonos.pawchive.drive.DriveUri
import su.afk.kemonos.pawchive.drive.PawDriveDownloads
import su.afk.kemonos.pawchive.posts.PostMark

/** What cannot be downloaded, and what the queue and the posts list do with it. */
class UnavailableFilesTest {

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)
    private val hashC = "c".repeat(64)

    @Test
    fun `only a missing file is gone - limits, outages and pages come back`() {
        assertEquals(FailureKind.GONE, DownloadFailures.kindOf(404))
        assertEquals(FailureKind.GONE, DownloadFailures.kindOf(410))
        listOf(429, 500, 502, 503, 403, 401, 1001, 1004, SourceFailure.LIMITED, SourceFailure.NOT_A_FILE, null).forEach {
            assertEquals("reason $it", FailureKind.LATER, DownloadFailures.kindOf(it))
        }
        listOf(SourceFailure.NEEDS_ACCOUNT, SourceFailure.ACCOUNT_CONFIRM, SourceFailure.ACCOUNT_UNAVAILABLE).forEach {
            assertEquals("reason $it", FailureKind.NEEDS_YOU, DownloadFailures.kindOf(it))
        }
    }

    @Test
    fun `a file recorded as gone is the same file under another host or name`() {
        val recorded = "https://file.pawchive.pw/data/aa/aa/$hashA.png?f=page01.png"
        val planned = "https://n3.pawchive.pw/data/aa/aa/$hashA.png?f=0001_2021_page01.png"

        assertEquals(FileIdentity.keyOf(recorded), FileIdentity.keyOf(planned))
    }

    @Test
    fun `a post whose missing files are the only ones left counts as done`() {
        val gone = setOf("h:$hashC")
        val have = setOf("h:$hashA", "h:$hashB")

        val mark = PostMark.of(setOf("h:$hashA", "h:$hashB", "h:$hashC"), have::contains, gone)!!

        assertEquals(PostMark(have = 2, total = 2, unavailable = 1), mark)
        assertTrue(mark.complete)
    }

    @Test
    fun `missing files do not count, the others still do`() {
        val mark = PostMark.of(setOf("h:$hashA", "h:$hashB", "h:$hashC"), setOf("h:$hashA")::contains, setOf("h:$hashC"))!!

        assertEquals(PostMark(have = 1, total = 2, unavailable = 1), mark)
        assertFalse(mark.complete)
    }

    @Test
    fun `a post where every file is gone has nothing to get`() {
        val mark = PostMark.of(setOf("h:$hashA"), { false }, setOf("h:$hashA"))!!

        assertEquals(0, mark.total)
        assertTrue(mark.complete)
    }

    @Test
    fun `a file downloaded before the source lost it stays downloaded`() {
        val mark = PostMark.of(setOf("h:$hashA"), { true }, setOf("h:$hashA"))!!

        assertEquals(PostMark(have = 1, total = 1, unavailable = 0), mark)
    }

    @Test
    fun `nothing downloaded and nothing gone - no mark`() {
        assertNull(PostMark.of(setOf("h:$hashA"), { false }, emptySet()))
        assertNull(PostMark.of(emptySet(), { true }, emptySet()))
    }

    @Test
    fun `a deleted Drive link is recorded apart from the files the queue downloads`() {
        val folder = DriveRef.Folder("1ZyXwVuTsRqPoNmLkJiHgFeDcBa98765")
        val file = DriveRef.File("1AbCdEfGhIjKlMnOpQrStUvWxYz012345")

        val folderKey = FileIdentity.keyOf(PawDriveDownloads.goneLinkUrl(folder))
        val fileLinkKey = FileIdentity.keyOf(PawDriveDownloads.goneLinkUrl(file))
        val openLinkKey = FileIdentity.keyOf(PawDriveDownloads.goneLinkUrl(DriveRef.Either(file.id)))

        assertEquals("g:link/folder:${folder.id}", folderKey)
        assertEquals("open?id= of the same file is the same link", fileLinkKey, openLinkKey)
        /** The downloaded file itself has its own key: a deleted link does not hide it from the posts list. */
        assertNotEquals(FileIdentity.keyOf(DriveUri(file).encode()), fileLinkKey)
    }
}
