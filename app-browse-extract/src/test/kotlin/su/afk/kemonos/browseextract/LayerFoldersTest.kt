package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.browseextract.layers.LayeredItem
import su.afk.kemonos.browseextract.layers.layerFoldersAt

/** The Edit list's folders and the files shown under each of them. */
class LayerFoldersTest {
    private fun item(vararg parts: String): LayeredItem {
        val folders = parts.dropLast(1)
        return LayeredItem(
            path = "/s/Pawchiv/" + parts.joinToString("/"),
            name = parts.last(),
            creator = folders.firstOrNull(),
            folders = folders,
            size = 1,
            modified = parts.size.toLong(),
        )
    }

    private val items = listOf(
        item("artist", "1002", "pack(1000)", "pack(10).psd"),
        item("artist", "1002", "pack(1000)", "pack(2).psd"),
        item("artist", "1001", "a.clip"),
        item("artist", "1001", "sub", "b.psd"),
        item("other", "9", "c.psd"),
    )

    @Test
    fun postFoldersShowFilesFromFoldersBelow() {
        val posts = layerFoldersAt(items, listOf("artist"), limit = 20)
        assertEquals(listOf("1001", "1002"), posts.map { it.name })
        val unpacked = posts.single { it.name == "1002" }
        assertEquals("the post's PSDs sit in the unpacked folder", listOf("pack(2).psd", "pack(10).psd"), unpacked.preview.map { it.name })
        assertEquals(2, unpacked.files)
        assertEquals(0, unpacked.more)
        assertEquals("own files first, then the folder below", listOf("a.clip", "b.psd"), posts.single { it.name == "1001" }.preview.map { it.name })
    }

    @Test
    fun creatorsAtTheTop() {
        val creators = layerFoldersAt(items, emptyList(), limit = 20)
        assertEquals(listOf("artist", "other"), creators.map { it.name })
        assertEquals(4, creators.first().files)
        assertEquals(listOf("artist"), creators.first().path)
    }

    @Test
    fun manyFilesShowTheFirstOnesAndCountTheRest() {
        val many = (1..25).map { item("artist", "7", "p$it.psd") }
        val post = layerFoldersAt(many, listOf("artist"), limit = 20).single()
        assertEquals(20, post.preview.size)
        assertEquals(5, post.more)
        assertEquals("p1.psd", post.preview.first().name)
        assertEquals("natural order: p20 before p21", "p20.psd", post.preview.last().name)
    }

    @Test
    fun filesRightHereAreNotAFolder() {
        val here = layerFoldersAt(items, listOf("artist", "1001"), limit = 20)
        assertEquals(listOf("sub"), here.map { it.name })
        assertTrue(here.single().preview.all { it.name == "b.psd" })
    }
}
