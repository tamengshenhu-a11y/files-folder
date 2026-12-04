package su.afk.kemonos.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.vault.browse.PostColumns
import su.afk.kemonos.vault.browse.PostFiles
import su.afk.kemonos.vault.browse.PostViewerState
import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.SortKey

class PostBrowseTest {

    private fun file(name: String, size: Long = 1, modified: Long = 0) =
        Entry(path = "/Pfile vault/c/post/$name", name = name, isDirectory = false, size = size, modified = modified)

    private fun folder(name: String) =
        Entry(path = "/Pfile vault/c/post/$name", name = name, isDirectory = true, size = 0, modified = 0, childCount = 0)

    private val a = file("a.jpg", size = 30, modified = 3)
    private val b = file("b.png", size = 10, modified = 1)
    private val c = file("c.zip", size = 20, modified = 2)
    private val d = file("d.jpg", size = 40, modified = 4)
    private val all = listOf(c, a, d, b)

    // ---- columns ------------------------------------------------------------------------------

    @Test
    fun pinchOutPastTheStepMeansFewerLargerTiles() {
        assertEquals(2, PostColumns.after(3, 1.3f))
        assertEquals(3, PostColumns.after(4, PostColumns.STEP))
    }

    @Test
    fun pinchInPastTheStepMeansMoreTiles() {
        assertEquals(4, PostColumns.after(3, 0.75f))
        assertEquals(3, PostColumns.after(2, 1f / PostColumns.STEP))
    }

    @Test
    fun smallPinchesChangeNothing() {
        assertNull(PostColumns.after(3, 1.1f))
        assertNull(PostColumns.after(3, 0.9f))
    }

    @Test
    fun countStaysBetweenTwoAndFour() {
        assertNull(PostColumns.after(2, 3f))
        assertNull(PostColumns.after(4, 0.2f))
        assertEquals(2, PostColumns.clamp(1))
        assertEquals(4, PostColumns.clamp(9))
        assertEquals(3, PostColumns.clamp(3))
    }

    // ---- the viewer's files -------------------------------------------------------------------

    @Test
    fun filesComeInTheLevelsOrderWithoutFolders() {
        val bySize = LevelSetting(key = SortKey.SIZE, ascending = false)
        assertEquals(listOf(d, a, c, b), PostFiles.arrange(all + folder("inner"), bySize))
        assertEquals(listOf(a, b, c, d), PostFiles.arrange(all, LevelSetting()))
    }

    @Test
    fun formatFilterApplies() {
        val jpgOnly = LevelSetting(extensions = setOf("jpg"))
        assertEquals(listOf(a, d), PostFiles.arrange(all, jpgOnly))
    }

    @Test
    fun aTappedFileLeftOutByTheNameFilterIsStillShown() {
        val setting = LevelSetting(extensions = setOf("jpg", "png"), query = "a")
        assertEquals(listOf(a), PostFiles.arrange(all, setting))
        /** b is a png (format kept) but its name has no "a": the name filter is left off. */
        assertEquals(listOf(a, b, d), PostFiles.arrange(all, setting, mustShow = b.path))
        /** c is a zip: the format filter is left off too. */
        assertEquals(listOf(a, b, c, d), PostFiles.arrange(all, setting, mustShow = c.path))
    }

    @Test
    fun aFileNoLongerInTheFolderDoesNotLiftTheFilter() {
        val jpgOnly = LevelSetting(extensions = setOf("jpg"))
        assertEquals(listOf(a, d), PostFiles.arrange(all, jpgOnly, mustShow = "/Pfile vault/c/post/gone.png"))
    }

    @Test
    fun theShownFileStaysThroughANewSort() {
        val before = listOf(a, b, c, d)
        val after = listOf(d, c, b, a)
        assertEquals(b.path, PostFiles.keep(before, b.path, after))
    }

    @Test
    fun aFilteredOutFileGivesWayToTheNextOneLeft() {
        val before = listOf(a, b, c, d)
        /** b and c go: d came after b. */
        assertEquals(d.path, PostFiles.keep(before, b.path, listOf(a, d)))
        /** Nothing after it is left: the nearest one before. */
        assertEquals(b.path, PostFiles.keep(before, d.path, listOf(a, b)))
    }

    @Test
    fun nothingLeftKeepsTheFileSoClearingTheFilterBringsItBack() {
        assertEquals(c.path, PostFiles.keep(listOf(a, b, c, d), c.path, emptyList()))
    }

    @Test
    fun aFileNotInTheOldListFallsBackToTheFirst() {
        assertEquals(a.path, PostFiles.keep(emptyList(), c.path, listOf(a, d)))
    }

    @Test
    fun viewerIndexFollowsTheCurrentFile() {
        val viewer = PostViewerState("/Pfile vault/c/post", "post", Level.FILES, listOf(a, b, c), b.path, emptyList(), 3, fromGrid = true)
        assertEquals(1, viewer.index)
        assertEquals(0, viewer.copy(current = "/elsewhere").index)
    }

    @Test
    fun picturesAndOtherFiles() {
        assertTrue(PostFiles.isPicture(a))
        assertTrue(PostFiles.isPicture(file("x.gif")))
        assertFalse(PostFiles.isPicture(c))
        assertFalse(PostFiles.isPicture(file("v.mp4")))
        assertTrue(PostFiles.hasPicture(file("v.mp4")))
        assertTrue(PostFiles.hasPicture(file("art.psd")))
        assertFalse(PostFiles.hasPicture(c))
        assertFalse(PostFiles.hasPicture(folder("inner")))
        assertEquals("解凍する", PostFiles.actionLabel(c))
        assertEquals("編集で開く", PostFiles.actionLabel(file("art.clip")))
        assertEquals("ほかのアプリで再生", PostFiles.actionLabel(file("v.mp4")))
        assertEquals("ほかのアプリで開く", PostFiles.actionLabel(file("notes.txt")))
    }
}
