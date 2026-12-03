package su.afk.kemonos.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.vault.store.VNode
import su.afk.kemonos.vault.store.VaultTree

/** The index's tree: names found at once, many additions in one step, and the same answers as a walk. */
class VaultTreeTest {

    private fun folder(id: String, parent: String, name: String) = VNode(id, parent, name, folder = true)
    private fun file(id: String, parent: String, name: String, size: Long = 1) = VNode(id, parent, name, folder = false, size = size)

    @Test
    fun `names are found as a walk would find them`() {
        val tree = VaultTree.of(
            "root",
            listOf(
                folder("a", "root", "作者"),
                folder("b", "a", "投稿"),
                file("f1", "b", "x.jpg"),
                file("f2", "b", "x.jpg"),
                /** A file and a folder of one name: the folder is the path's, the first is the name's. */
                file("f3", "a", "same"),
                folder("c", "a", "same"),
            ),
        )
        assertEquals("b", tree.folderAt(listOf("作者", "投稿")))
        assertEquals("root", tree.folderAt(emptyList()))
        assertNull(tree.folderAt(listOf("作者", "ない")))
        assertEquals("f1", tree.childNamed("b", "x.jpg")?.id)
        assertEquals("c", tree.folderAt(listOf("作者", "same")))
        assertEquals("f3", tree.childNamed("a", "same")?.id)
        assertEquals(2, tree.countIn("b"))
    }

    @Test
    fun `many additions in one step keep every folder right`() {
        var tree = VaultTree.of("root", listOf(folder("a", "root", "a"), folder("b", "root", "b")))
        /** A pack's hundred members, a file moved, a file added twice. */
        val members = List(100) { file("p~$it", "a", "m$it.jpg") }
        tree = tree.plusAll(members + file("x", "a", "x.jpg") + file("x", "b", "x.jpg") + file("y", "b", "y.jpg") + file("y", "b", "y.jpg"))
        assertEquals(100 + 0, tree.childrenOf("a").count { it.id.startsWith("p~") })
        assertNull("x moved on to b", tree.childNamed("a", "x.jpg"))
        assertEquals(listOf("x", "y"), tree.childrenOf("b").map { it.id })
        /** Moved back in a later step. */
        tree = tree.plus(file("x", "a", "x.jpg"))
        assertEquals("a", tree.node("x")?.parent)
        assertEquals(listOf("y"), tree.childrenOf("b").map { it.id })
        assertEquals(101, tree.countIn("a"))
        assertEquals("p~42", tree.childNamed("a", "m42.jpg")?.id)
        tree = tree.minus("p~42")
        assertNull(tree.childNamed("a", "m42.jpg"))
        assertEquals("100 members - 1 + x + y", 101, tree.statsOf("root").files)
    }

    @Test
    fun `a large folder is looked up quickly`() {
        val n = 50_000
        val tree = VaultTree.of("root", listOf(folder("big", "root", "big")) + List(n) { file("f$it", "big", "photo_$it.jpg") })
        val started = System.nanoTime()
        /** A screen of pictures looks up its paths again and again (every tile, every redraw). */
        repeat(20_000) { i -> assertEquals("f${i % n}", tree.childNamed(tree.folderAt(listOf("big"))!!, "photo_${i % n}.jpg")?.id) }
        val ms = (System.nanoTime() - started) / 1_000_000
        println("20,000 lookups in a folder of $n: $ms ms")
        assertTrue("$ms ms", ms < 2_000)
        /** Adding a pack to it copies the folder's list once, not a hundred times. */
        val adding = System.nanoTime()
        var t = tree
        repeat(10) { k -> t = t.plusAll(List(100) { file("p$k~$it", "big", "new_${k}_$it.jpg") }) }
        val addMs = (System.nanoTime() - adding) / 1_000_000
        println("10 packs of 100 into the folder of $n: $addMs ms")
        assertEquals(n + 1_000, t.countIn("big"))
    }
}
