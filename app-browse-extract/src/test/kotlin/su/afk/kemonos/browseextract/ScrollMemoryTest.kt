package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.ui.scroll.ScrollMemory
import su.afk.kemonos.ui.scroll.ScrollSpot
import su.afk.kemonos.ui.scroll.SpotStore

class ScrollMemoryTest {

    private class MapStore : SpotStore {
        val map = LinkedHashMap<String, String>()
        override fun all() = map.toMap()
        override fun put(key: String, value: String) {
            map[key] = value
        }
        override fun remove(keys: Collection<String>) {
            keys.forEach(map::remove)
        }
    }

    @Test
    fun `each folder keeps its own place, also after a restart`() {
        val store = MapStore()
        val memory = ScrollMemory(store)
        val a = ScrollMemory.folderKey("/s/Pawchiv", listOf("creator"), grid = false)
        val b = ScrollMemory.folderKey("/s/Pawchiv", listOf("creator", "123"), grid = false)
        memory.put(a, ScrollSpot(40, 12))
        memory.put(b, ScrollSpot(3, 0))

        val reopened = ScrollMemory(store)
        assertEquals(ScrollSpot(40, 12), reopened.get(a))
        assertEquals(ScrollSpot(3, 0), reopened.get(b))
        assertNull("tiles of the same folder are another list", reopened.get(ScrollMemory.folderKey("/s/Pawchiv", listOf("creator"), grid = true)))
    }

    @Test
    fun `back at the top nothing is kept`() {
        val store = MapStore()
        val memory = ScrollMemory(store)
        memory.put("k", ScrollSpot(5, 5))
        memory.put("k", ScrollSpot(0, 0))
        assertNull(memory.get("k"))
        assertEquals(emptyMap<String, String>(), store.map)
    }

    @Test
    fun `the oldest places go first when there are too many`() {
        var now = 0L
        val memory = ScrollMemory(MapStore()) { now }
        repeat(ScrollMemory.LIMIT + 1) { i ->
            now = i.toLong()
            memory.put("k$i", ScrollSpot(i + 1, 0))
        }
        assertNull(memory.get("k0"))
        assertEquals(ScrollSpot(ScrollMemory.LIMIT + 1, 0), memory.get("k${ScrollMemory.LIMIT}"))
    }
}
