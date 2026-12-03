package su.afk.kemonos.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.vault.store.ImportRules
import su.afk.kemonos.vault.store.VNode
import su.afk.kemonos.vault.store.VaultTree

class ImportRulesTest {

    private val tree = VaultTree.of(
        "root",
        listOf(
            VNode("c", "root", "作者", folder = true),
            VNode("p", "c", "投稿", folder = true),
            VNode("f1", "p", "1.jpg", folder = false, size = 100, modified = 1_000_000),
            VNode("f2", "p", "2 (2).png", folder = false, size = 50, modified = 0),
        ),
    )

    @Test
    fun `paths keep the folders below the picked one`() {
        assertEquals(listOf("作者", "投稿", "1.jpg"), ImportRules.segments("Pawchiv", listOf("作者", "投稿", "1.jpg"), includeFolder = false))
        assertEquals(listOf("写真", "旅行", "a.jpg"), ImportRules.segments("写真", listOf("旅行", "a.jpg"), includeFolder = true))
        assertEquals(listOf("_", "a_b"), ImportRules.segments("x", listOf("..", "a/b"), includeFolder = false))
    }

    @Test
    fun `save folders laid out like the vault go in without their own name`() {
        assertFalse(ImportRules.suggestIncludeFolder("Pawchiv"))
        assertFalse(ImportRules.suggestIncludeFolder("pawchiv"))
        assertTrue(ImportRules.suggestIncludeFolder("Pictures"))
    }

    @Test
    fun `hidden and half written files are left`() {
        assertTrue(ImportRules.skipFile(".nomedia"))
        assertTrue(ImportRules.skipFile("movie.mp4.part"))
        assertTrue(ImportRules.skipFile("a.zip.crdownload"))
        assertFalse(ImportRules.skipFile("a.zip"))
        assertTrue(ImportRules.skipFolder(".thumbnails"))
        assertFalse(ImportRules.skipFolder("投稿"))
    }

    @Test
    fun `a file the vault has at the same place is not sent again`() {
        assertTrue(ImportRules.inVault(tree, listOf("作者", "投稿", "1.jpg"), 100))
        /** A numbered copy made by an earlier upload counts too. */
        assertTrue(ImportRules.inVault(tree, listOf("作者", "投稿", "2.png"), 50))
        assertFalse(ImportRules.inVault(tree, listOf("作者", "投稿", "1.jpg"), 101))
        assertFalse(ImportRules.inVault(tree, listOf("作者", "別", "1.jpg"), 100))
        assertFalse(ImportRules.inVault(tree, listOf("作者", "投稿", "1.jpg"), -1))
        assertFalse(ImportRules.inVault(null, listOf("作者", "投稿", "1.jpg"), 100))
    }

    @Test
    fun `originals go only when the time matches too`() {
        assertTrue(ImportRules.safeToDelete(tree, listOf("作者", "投稿", "1.jpg"), 100, 1_000_500))
        assertFalse(ImportRules.safeToDelete(tree, listOf("作者", "投稿", "1.jpg"), 100, 9_000_000))
        /** The phone gave no time: place, name and size decide. */
        assertTrue(ImportRules.safeToDelete(tree, listOf("作者", "投稿", "1.jpg"), 100, 0))
        assertFalse(ImportRules.safeToDelete(tree, listOf("作者", "投稿", "1.jpg"), 99, 1_000_000))
    }
}
