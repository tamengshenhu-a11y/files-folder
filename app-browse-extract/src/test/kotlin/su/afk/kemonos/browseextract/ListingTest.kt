package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.browseextract.files.Entry
import su.afk.kemonos.browseextract.files.ListFilter
import su.afk.kemonos.browseextract.files.Listing
import su.afk.kemonos.browseextract.files.NaturalOrder
import su.afk.kemonos.browseextract.files.SortKey
import su.afk.kemonos.browseextract.files.SortOrder

class ListingTest {

    private fun file(name: String, size: Long = 0, modified: Long = 0) =
        Entry(path = "/r/$name", name = name, isDirectory = false, size = size, modified = modified)

    private fun dir(name: String, size: Long = -1, modified: Long = 0) =
        Entry(path = "/r/$name", name = name, isDirectory = true, size = size, modified = modified)

    private val sample = listOf(
        file("10.png", size = 300, modified = 3),
        file("2.png", size = 100, modified = 9),
        file("b.zip", size = 900, modified = 1),
        file("A.psd", size = 500, modified = 5),
        dir("creatorB", size = 10, modified = 2),
        dir("creatorA", size = 20, modified = 8),
    )

    private fun names(list: List<Entry>) = list.map { it.name }

    @Test
    fun `name order is natural and case-insensitive, folders first`() {
        val asc = Listing.arrange(sample, SortOrder(SortKey.NAME, true), ListFilter())
        assertEquals(listOf("creatorA", "creatorB", "2.png", "10.png", "A.psd", "b.zip"), names(asc))

        val desc = Listing.arrange(sample, SortOrder(SortKey.NAME, false), ListFilter())
        assertEquals(listOf("creatorB", "creatorA", "b.zip", "A.psd", "10.png", "2.png"), names(desc))
    }

    @Test
    fun `added date orders by modification time`() {
        val newest = Listing.arrange(sample, SortOrder(SortKey.ADDED, false), ListFilter())
        assertEquals(listOf("creatorA", "creatorB", "2.png", "A.psd", "10.png", "b.zip"), names(newest))
    }

    @Test
    fun `size order keeps folders whose size is not known yet at the end`() {
        val entries = sample + dir("counting")
        val largest = Listing.arrange(entries, SortOrder(SortKey.SIZE, false), ListFilter())
        assertEquals(listOf("creatorA", "creatorB", "counting", "b.zip", "A.psd", "10.png", "2.png"), names(largest))

        val smallest = Listing.arrange(entries, SortOrder(SortKey.SIZE, true), ListFilter())
        assertEquals(listOf("creatorB", "creatorA", "counting", "2.png", "10.png", "A.psd", "b.zip"), names(smallest))
    }

    @Test
    fun `format order groups by extension`() {
        val byFormat = Listing.arrange(sample, SortOrder(SortKey.FORMAT, true), ListFilter())
        assertEquals(listOf("creatorA", "creatorB", "2.png", "10.png", "A.psd", "b.zip"), names(byFormat))
    }

    @Test
    fun `format filter keeps folders so they can still be opened`() {
        val pngs = Listing.arrange(sample, SortOrder(), ListFilter(extensions = setOf("png")))
        assertEquals(listOf("creatorA", "creatorB", "2.png", "10.png"), names(pngs))
    }

    @Test
    fun `name filter matches part of the name in folders and files`() {
        val found = Listing.arrange(sample, SortOrder(), ListFilter(query = "creatora"))
        assertEquals(listOf("creatorA"), names(found))

        val both = Listing.arrange(sample, SortOrder(), ListFilter(extensions = setOf("zip", "psd"), query = "a"))
        assertEquals(listOf("creatorA", "creatorB", "A.psd"), names(both))
    }

    @Test
    fun `extension chips come most common first`() {
        val chips = Listing.extensionsIn(sample + file("c.png") + file("README"))
        assertEquals(listOf("png" to 3, "" to 1, "psd" to 1, "zip" to 1), chips)
    }

    @Test
    fun `natural order handles padding and long numbers`() {
        val sorted = listOf("img10", "img2", "img02", "img1", "img", "img100000000000000000001")
            .sortedWith(NaturalOrder)
        assertEquals(listOf("img", "img1", "img2", "img02", "img10", "img100000000000000000001"), sorted)
        assertTrue(NaturalOrder.compare("0012_20260824_a_01.zip", "0012_20260824_a_02.zip") < 0)
    }
}
