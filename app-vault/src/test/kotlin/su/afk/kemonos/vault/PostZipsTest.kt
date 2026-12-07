package su.afk.kemonos.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.vault.browse.PostFiles
import su.afk.kemonos.vault.browse.PostScope
import su.afk.kemonos.vault.browse.PostZips
import su.afk.kemonos.vault.browse.ZipView
import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.ListFilter
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.files.SortOrder

class PostZipsTest {

    private val post = "/Pfile vault/creator/10831640"

    private fun file(relative: String, size: Long = 1, modified: Long = 0) =
        Entry(path = "$post/$relative", name = relative.substringAfterLast('/'), isDirectory = false, size = size, modified = modified)

    private fun folder(name: String) =
        Entry(path = "$post/$name", name = name, isDirectory = true, size = 0, modified = 0, childCount = 1)

    private fun names(list: List<Entry>) = list.map { it.path.removePrefix("$post/") }

    /**
     * A post as downloads leave it: its own files numbered by their place
     * among the attachments, and two zips unpacked into folders named like them.
     */
    private val own = listOf(
        file("0012_20260824_t_09.pdf"),
        file("0012_20260824_t_10.png"),
        file("0012_20260824_t_02.png"),
        file("0012_20260824_t_05.mp4"),
        file("0012_20260824_t_04.gif"),
        file("0012_20260824_t_01.jpg"),
        file("0012_20260824_t_08.psd"),
        file("0012_20260824_t_11.txt"),
    )
    private val zip3 = listOf(
        file("0012_20260824_t_03/0012_20260824_t_10.png"),
        file("0012_20260824_t_03/0012_20260824_t_02.gif"),
        file("0012_20260824_t_03/0012_20260824_t_01.png"),
    )
    private val zip7 = listOf(
        file("0012_20260824_t_07/0012_20260824_t_01.mp4"),
        file("0012_20260824_t_07/0012_20260824_t_02.png"),
    )
    private val everything = own + zip7 + zip3

    // ---- expanded into the post ---------------------------------------------------------------

    @Test
    fun picturesThenZipsThenGifVideoPdfAndTheRest() {
        assertEquals(
            listOf(
                "0012_20260824_t_01.jpg",
                "0012_20260824_t_02.png",
                "0012_20260824_t_10.png",
                "0012_20260824_t_03/0012_20260824_t_01.png",
                "0012_20260824_t_03/0012_20260824_t_02.gif",
                "0012_20260824_t_03/0012_20260824_t_10.png",
                "0012_20260824_t_07/0012_20260824_t_01.mp4",
                "0012_20260824_t_07/0012_20260824_t_02.png",
                "0012_20260824_t_04.gif",
                "0012_20260824_t_05.mp4",
                "0012_20260824_t_09.pdf",
                "0012_20260824_t_08.psd",
                "0012_20260824_t_11.txt",
            ),
            names(PostZips.expanded(post, everything)),
        )
    }

    @Test
    fun numbersReadAsNumbersInsideAZip() {
        val zip = listOf(file("pack/10.png"), file("pack/2.png"), file("pack/1.png"))
        assertEquals(listOf("pack/1.png", "pack/2.png", "pack/10.png"), names(PostZips.expanded(post, zip)))
    }

    @Test
    fun zipsGoInTheOrderOfTheirNames() {
        val files = listOf(file("x_10/a.png"), file("x_2/a.png"), file("x_1/a.png"))
        assertEquals(listOf("x_1/a.png", "x_2/a.png", "x_10/a.png"), names(PostZips.expanded(post, files)))
    }

    @Test
    fun aFolderInsideAZipStaysTogether() {
        val files = listOf(file("z/b/1.png"), file("z/a/2.png"), file("z/a/1.png"), file("z/c.png"))
        assertEquals(listOf("z/a/1.png", "z/a/2.png", "z/b/1.png", "z/c.png"), names(PostZips.expanded(post, files)))
    }

    @Test
    fun anArchiveNotUnpackedStandsAmongTheZips() {
        val files = listOf(file("t_05.mp4"), file("t_04.zip"), file("t_03/1.png"), file("t_01.png"))
        assertEquals(listOf("t_01.png", "t_03/1.png", "t_04.zip", "t_05.mp4"), names(PostZips.expanded(post, files)))
    }

    @Test
    fun aPostWithoutZipsIsInTheSameGroups() {
        val files = listOf(file("03.mp4"), file("02.gif"), file("01.png"), file("04.png"))
        assertEquals(listOf("01.png", "04.png", "02.gif", "03.mp4"), names(PostZips.expanded(post, files)))
    }

    @Test
    fun foldersThemselvesAreNotFiles() {
        val files = listOf(folder("t_03"), file("t_03/1.png"), file("t_01.png"))
        assertEquals(listOf("t_01.png", "t_03/1.png"), names(PostZips.expanded(post, files)))
    }

    @Test
    fun zToATurnsTheWholePostRound() {
        val expected = names(PostZips.expanded(post, everything)).asReversed()
        assertEquals(expected, names(PostZips.arrange(post, everything, SortOrder(SortKey.NAME, ascending = false), ListFilter())))
    }

    @Test
    fun otherSortsPutAllFilesTogether() {
        val files = listOf(file("b.png", size = 3), file("z/a.png", size = 1), file("c.gif", size = 2))
        assertEquals(
            listOf("z/a.png", "c.gif", "b.png"),
            names(PostZips.arrange(post, files, SortOrder(SortKey.SIZE, ascending = true), ListFilter())),
        )
    }

    @Test
    fun theFilterReachesIntoTheZips() {
        val kept = PostZips.arrange(post, everything, SortOrder(), ListFilter(extensions = setOf("gif")))
        assertEquals(listOf("0012_20260824_t_03/0012_20260824_t_02.gif", "0012_20260824_t_04.gif"), names(kept))
    }

    // ---- one zip ----------------------------------------------------------------------------

    @Test
    fun oneZipByItsPathInside() {
        val zip = "$post/z"
        val files = listOf(file("z/b/1.png"), file("z/10.png"), file("z/a/1.png"), file("z/2.png"))
        assertEquals(
            listOf("z/2.png", "z/10.png", "z/a/1.png", "z/b/1.png"),
            names(PostZips.arrangeWithin(zip, files, SortOrder(), ListFilter())),
        )
        assertEquals(
            listOf("z/b/1.png", "z/a/1.png", "z/10.png", "z/2.png"),
            names(PostZips.arrangeWithin(zip, files, SortOrder(SortKey.NAME, ascending = false), ListFilter())),
        )
    }

    // ---- buttons -------------------------------------------------------------------------------

    @Test
    fun oneButtonPerZipInNameOrder() {
        val children = listOf(file("t_01.png"), folder("t_10"), folder("t_3"))
        val zips = PostZips.zipsOf(children) { if (it.name == "t_3") 4 else 12 }
        assertEquals(listOf("zip1", "zip2"), zips.map { it.label })
        assertEquals(listOf("t_3", "t_10"), zips.map { it.name })
        assertEquals(listOf(4, 12), zips.map { it.files })
    }

    @Test
    fun aSingleZipIsJustZip() {
        val zips = PostZips.zipsOf(listOf(folder("t_03"), file("t_01.png"))) { 3 }
        assertEquals(listOf("zip"), zips.map { it.label })
    }

    @Test
    fun noFoldersNoButtons() {
        assertEquals(emptyList<Any>(), PostZips.zipsOf(listOf(file("a.png"))) { 0 })
    }

    @Test
    fun pressingTheShownZipGoesBackToThePost() {
        assertEquals("$post/z", PostZips.toggle(null, "$post/z"))
        assertNull(PostZips.toggle("$post/z", "$post/z"))
        assertEquals("$post/y", PostZips.toggle("$post/z", "$post/y"))
    }

    @Test
    fun aChosenZipThatIsGoneIsNotShown() {
        val zips = PostZips.zipsOf(listOf(folder("a"))) { 1 }
        assertEquals("$post/a", PostZips.shown("$post/a", zips)?.path)
        assertNull(PostZips.shown("$post/b", zips))
        assertNull(PostZips.shown(null, zips))
    }

    // ---- what a folder shows ----------------------------------------------------------------

    @Test
    fun onlyPostsFollowTheSetting() {
        assertEquals(PostScope.Own, PostZips.scopeOf(ZipView.EXPAND, isPost = false, chosenZip = null))
        assertEquals(PostScope.Own, PostZips.scopeOf(ZipView.BUTTONS, isPost = false, chosenZip = "$post/z"))
        assertEquals(PostScope.Expanded, PostZips.scopeOf(ZipView.EXPAND, isPost = true, chosenZip = "$post/z"))
        assertEquals(PostScope.Zip("$post/z"), PostZips.scopeOf(ZipView.BUTTONS, isPost = true, chosenZip = "$post/z"))
        assertEquals(PostScope.Own, PostZips.scopeOf(ZipView.BUTTONS, isPost = true, chosenZip = null))
    }

    @Test
    fun theSettingIsReadBackAndDefaultsToExpanded() {
        assertEquals(ZipView.BUTTONS, ZipView.of("BUTTONS"))
        assertEquals(ZipView.EXPAND, ZipView.of(null))
        assertEquals(ZipView.EXPAND, ZipView.of("gone"))
    }

    @Test
    fun scrollPositionsAreKeptApart() {
        assertEquals("", PostZips.memoryTag(PostScope.Own))
        assertEquals("|zips", PostZips.memoryTag(PostScope.Expanded))
        assertEquals("|zip:t_03", PostZips.memoryTag(PostScope.Zip("$post/t_03")))
    }

    // ---- the viewer -------------------------------------------------------------------------------

    @Test
    fun theViewerPagesThroughTheExpandedPostInTheSameOrder() {
        val arrange = { files: List<Entry>, order: SortOrder, filter: ListFilter ->
            PostZips.arrangeIn(PostScope.Expanded, post, files, order, filter)
        }
        val tapped = "$post/0012_20260824_t_03/0012_20260824_t_02.gif"
        val pages = PostFiles.arrange(everything, LevelSetting(), mustShow = tapped, arrange = arrange)
        assertEquals(names(PostZips.expanded(post, everything)), names(pages))
        /** Numbered on: the zip's first file comes right after the post's own three pictures. */
        assertEquals(3, pages.indexOfFirst { it.path == "$post/0012_20260824_t_03/0012_20260824_t_01.png" })
    }

    @Test
    fun aTappedFileTheFilterHidesIsStillShown() {
        val arrange = { files: List<Entry>, order: SortOrder, filter: ListFilter ->
            PostZips.arrangeIn(PostScope.Expanded, post, files, order, filter)
        }
        val tapped = "$post/0012_20260824_t_07/0012_20260824_t_01.mp4"
        val pages = PostFiles.arrange(everything, LevelSetting(extensions = setOf("png")), mustShow = tapped, arrange = arrange)
        assertEquals(true, pages.any { it.path == tapped })
    }
}
