package su.afk.kemonos.ui.scroll

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A list coming back to its place while its pages arrive. */
class FollowTest {
    /** A pretend list: where it is, and the scrolls asked of it. */
    private class FakeList {
        var first = 0
        val scrolls = mutableListOf<Int>()
        suspend fun scroll(index: Int, offset: Int) {
            first = index
            scrolls += index
        }
    }

    @Test
    fun placeInsideGoesStraightThere() = runBlocking {
        val list = FakeList()
        val follow = Follow()
        follow.go(ScrollSpot(30, 12), count = 50, now = 0, first = { list.first }, scroll = list::scroll)
        assertEquals(30, list.first)
        assertNull(follow.target)
    }

    @Test
    fun placeFurtherFollowsThePages() = runBlocking {
        val list = FakeList()
        val follow = Follow()
        follow.go(ScrollSpot(120, 0), count = 50, now = 0, first = { list.first }, scroll = list::scroll)
        assertEquals("waits at the end of what is there", 49, list.first)
        assertEquals(ScrollSpot(120, 0), follow.target)

        follow.more(count = 100, now = list.first, first = { list.first }, scroll = list::scroll)
        assertEquals(99, list.first)
        assertEquals(ScrollSpot(120, 0), follow.target)

        follow.more(count = 150, now = list.first, first = { list.first }, scroll = list::scroll)
        assertEquals("there at last", 120, list.first)
        assertNull(follow.target)
    }

    @Test
    fun theirOwnScrollWins() = runBlocking {
        val list = FakeList()
        val follow = Follow()
        follow.go(ScrollSpot(120, 0), count = 50, now = 0, first = { list.first }, scroll = list::scroll)
        list.first = 20 // the person scrolled up meanwhile
        follow.more(count = 100, now = list.first, first = { list.first }, scroll = list::scroll)
        assertEquals(20, list.first)
        assertNull(follow.target)
        assertEquals(listOf(49), list.scrolls)
    }

    @Test
    fun emptyListWaits() = runBlocking {
        val list = FakeList()
        val follow = Follow()
        follow.go(ScrollSpot(5, 0), count = 0, now = 0, first = { list.first }, scroll = list::scroll)
        assertEquals(emptyList<Int>(), list.scrolls)
    }
}
