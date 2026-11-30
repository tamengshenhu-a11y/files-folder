package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.pawchive.storage.relocatedPath

class RelocatedPathTest {

    private val staging = "/storage/emulated/0/Android/data/su.afk.kemonos.browseextract/files/staging"
    private val downloads = "/storage/emulated/0/Download"
    private val bases = listOf(staging, downloads)
    private val finalRoot: (String) -> String = { name -> "/storage/emulated/0/$name" }

    @Test
    fun aStagedFileGoesToTheSaveFolderWithTheSameLayout() {
        assertEquals(
            "/storage/emulated/0/Pawchiv/creator/9100/0000_00000000_post_01.zip",
            relocatedPath("$staging/Pawchiv/creator/9100/0000_00000000_post_01.zip", bases, finalRoot),
        )
    }

    @Test
    fun aFileInDownloadGoesAboveIt() {
        assertEquals(
            "/storage/emulated/0/KemonosPawchive/creator/1/a.png",
            relocatedPath("$downloads/KemonosPawchive/creator/1/a.png", bases, finalRoot),
        )
    }

    @Test
    fun atTheTopOfStorageTheFolderNameIsDropped() {
        assertEquals(
            "/storage/emulated/0/creator/1/a.png",
            relocatedPath("$staging/Pawchiv/creator/1/a.png", bases) { "/storage/emulated/0/" },
        )
    }

    @Test
    fun filesElsewhereOrOddPathsStayAsTheyAre() {
        assertNull(relocatedPath("/storage/emulated/0/Pictures/a.png", bases, finalRoot))
        /** Directly in the base, outside any save folder. */
        assertNull(relocatedPath("$downloads/a.png", bases, finalRoot))
        assertNull(relocatedPath("$downloads/Pawchiv/../../etc/a.png", bases, finalRoot))
        /** A folder that only starts like the base. */
        assertNull(relocatedPath("/storage/emulated/0/Downloads2/Pawchiv/a.png", bases, finalRoot))
    }
}
