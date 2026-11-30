package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.pawchive.download.FileIdentity
import su.afk.kemonos.pawchive.drive.DocType
import su.afk.kemonos.pawchive.drive.DriveLinks
import su.afk.kemonos.pawchive.drive.DriveRef
import su.afk.kemonos.pawchive.drive.DriveRefText
import su.afk.kemonos.pawchive.drive.DriveUri
import su.afk.kemonos.pawchive.drive.UniqueNames

class DriveLinksTest {

    private val fileId = "1AbCdEfGhIjKlMnOpQrStUvWxYz012345"
    private val folderId = "1ZyXwVuTsRqPoNmLkJiHgFeDcBa98765"
    private val oldId = "0B9P1L--7Wd2vTesTiD0nLy0"

    @Test
    fun `finds file and folder links in a post as written by the source`() {
        val html = """
            <p><a href="https://drive.google.com/file/d/$fileId/view?usp=drivesdk">https://drive.google.com/file/d/$fileId/view?usp=drivesdk</a></p>
            <p>Finished comics: <a href="https://drive.google.com/drive/folders/$folderId?usp=sharing">Google Drive</a></p>
        """.trimIndent()

        val refs = DriveLinks.find(html)

        assertEquals(listOf(DriveRef.File(fileId), DriveRef.Folder(folderId)), refs)
    }

    @Test
    fun `every way of writing a link is understood`() {
        assertEquals(DriveRef.File(fileId), DriveLinks.parse("https://drive.google.com/file/u/1/d/$fileId/edit"))
        assertEquals(DriveRef.File(oldId), DriveLinks.parse("https://drive.google.com/uc?id=$oldId&export=download"))
        assertEquals(DriveRef.File(fileId), DriveLinks.parse("https://docs.google.com/uc?export=download&id=$fileId"))
        assertEquals(DriveRef.File(fileId), DriveLinks.parse("https://drive.usercontent.google.com/download?id=$fileId&export=download"))
        assertEquals(DriveRef.Folder(folderId), DriveLinks.parse("https://drive.google.com/drive/u/0/folders/$folderId"))
        assertEquals(DriveRef.Folder(folderId), DriveLinks.parse("https://drive.google.com/drive/mobile/folders/$folderId"))
        assertEquals(DriveRef.Folder(folderId), DriveLinks.parse("https://drive.google.com/folderview?id=$folderId&usp=sharing"))
        assertEquals(DriveRef.Either(fileId), DriveLinks.parse("https://drive.google.com/open?id=$fileId"))
        assertEquals(DriveRef.Doc(DocType.DOCUMENT, fileId), DriveLinks.parse("https://docs.google.com/document/d/$fileId/edit?usp=sharing"))
        assertEquals(DriveRef.Doc(DocType.SPREADSHEET, fileId), DriveLinks.parse("https://docs.google.com/spreadsheets/d/$fileId/edit#gid=0"))
        assertEquals(DriveRef.Doc(DocType.PRESENTATION, fileId), DriveLinks.parse("https://docs.google.com/presentation/d/$fileId/edit"))
    }

    @Test
    fun `the resource key is kept, and a link with it wins over the same link without`() {
        val text = """
            https://drive.google.com/drive/folders/$folderId
            <a href="https://drive.google.com/drive/folders/$folderId?resourcekey=0-AbC_dE-fG&amp;usp=sharing">x</a>
        """.trimIndent()

        assertEquals(listOf(DriveRef.Folder(folderId, "0-AbC_dE-fG")), DriveLinks.find(text))
    }

    @Test
    fun `a link wrapped in a redirector is found too`() {
        val text = """<a href="https://www.google.com/url?q=https%3A%2F%2Fdrive.google.com%2Ffile%2Fd%2F$fileId%2Fview&amp;sa=D">here</a>"""

        assertEquals(listOf(DriveRef.File(fileId)), DriveLinks.find(text))
    }

    @Test
    fun `links without a scheme in plain text count, other sites and short ids do not`() {
        val text = "mirror: drive.google.com/file/d/$fileId/view , mega: https://mega.nz/file/abc , bad https://drive.google.com/file/d/short/view"

        assertEquals(listOf(DriveRef.File(fileId)), DriveLinks.find(text))
        assertNull(DriveLinks.parse("https://drive.google.com/drive/my-drive"))
        assertTrue(DriveLinks.find(null).isEmpty())
    }

    @Test
    fun `download link names the file and keeps the key and the account apart from it`() {
        val uri = DriveUri(DriveRef.File(fileId, "0-key"), account = "someone+tag@example.com")
        val text = uri.encode()

        assertEquals("gdrive://file/$fileId?rk=0-key&acct=someone%2Btag%40example.com", text)
        assertEquals(uri, DriveUri.parse(text))
        /** Identity of the file: the id, case kept, whichever account fetches it. */
        assertEquals("g:file/$fileId", FileIdentity.keyOf(text))
        assertEquals(FileIdentity.keyOf(DriveUri(DriveRef.File(fileId)).encode()), FileIdentity.keyOf(text))
        assertEquals("https://drive.google.com/file/d/$fileId/view?resourcekey=0-key", uri.webUrl())
    }

    @Test
    fun `documents get their own download link`() {
        val uri = DriveUri(DriveRef.Doc(DocType.SPREADSHEET, fileId))

        assertEquals("gdrive://doc/spreadsheets/$fileId", uri.encode())
        assertEquals(uri, DriveUri.parse(uri.encode()))
        assertEquals("g:doc/spreadsheets/$fileId", FileIdentity.keyOf(uri.encode()))
        assertNull(DriveUri.parse("gdrive://folder/$folderId"))
        assertNull(DriveUri.parse("https://drive.google.com/file/d/$fileId/view"))
    }

    @Test
    fun `waiting links are written as text and read back`() {
        listOf(
            DriveRef.File(fileId),
            DriveRef.Folder(folderId, "0-key"),
            DriveRef.Either(oldId),
            DriveRef.Doc(DocType.PRESENTATION, fileId, "0-k"),
        ).forEach { ref -> assertEquals(ref, DriveRefText.decode(DriveRefText.encode(ref))) }
        assertNull(DriveRefText.decode("nonsense"))
    }

    @Test
    fun `names in one folder never repeat`() {
        val names = UniqueNames()

        assertEquals("page.png", names.unique("page.png"))
        assertEquals("page (2).png", names.unique("page.png"))
        assertEquals("Page (3).png", names.unique("Page.png"))
        assertEquals("notes", names.unique("notes"))
        assertEquals("notes (2)", names.unique("notes"))
        assertEquals("a_b.txt", names.unique("a/b.txt"))
    }
}
