package su.afk.kemonos.browseextract

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import su.afk.kemonos.browseextract.files.TopFolderRules
import java.io.File

class TopFoldersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `creator folders are found by the downloader's names, two levels down`() {
        val byPost = tmp.newFolder("cingqueen(1000)", "8812")
        File(byPost, "0003_20260520_限定_01.zip").writeText("x")
        val flat = tmp.newFolder("hamu")
        File(flat, "0001_20260301_title_02(001).png").writeText("x")
        val unpackedOnly = tmp.newFolder("ringo", "2001", "0001_20260105_線画_01")

        assertTrue(TopFolderRules.holdsDownloads(File(tmp.root, "cingqueen(1000)")))
        assertTrue(TopFolderRules.holdsDownloads(File(tmp.root, "hamu")))
        assertTrue(TopFolderRules.holdsDownloads(File(tmp.root, "ringo")))
        assertTrue(unpackedOnly.isDirectory)
    }

    @Test
    fun `other folders at the top of storage are left out`() {
        File(tmp.newFolder("Telegram", "Telegram Images"), "IMG_20260101_123456.jpg").writeText("x")
        File(tmp.newFolder("deep", "a", "b"), "0001_20260301_title_01.png").writeText("x")

        assertFalse(TopFolderRules.holdsDownloads(File(tmp.root, "Telegram")))
        assertFalse("three levels down is not a creator folder", TopFolderRules.holdsDownloads(File(tmp.root, "deep")))
    }

    @Test
    fun `system folders, hidden choices and added choices`() {
        assertFalse(TopFolderRules.isTarget("DCIM", detected = true, added = emptySet(), hidden = emptySet()))
        assertFalse(TopFolderRules.isTarget(".thumbnails", detected = true, added = emptySet(), hidden = emptySet()))
        assertTrue(TopFolderRules.isTarget("hamu", detected = true, added = emptySet(), hidden = emptySet()))
        assertFalse(TopFolderRules.isTarget("hamu", detected = true, added = emptySet(), hidden = setOf("hamu")))
        assertTrue(TopFolderRules.isTarget("old works", detected = false, added = setOf("old works"), hidden = emptySet()))
        assertTrue(TopFolderRules.isTarget("Download", detected = false, added = setOf("Download"), hidden = emptySet()))
    }
}
