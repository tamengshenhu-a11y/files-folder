package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.browseextract.files.ViewMode
import su.afk.kemonos.browseextract.files.ViewModes

class ViewModesTest {

    private val root = emptyList<String>()
    private val hamu = listOf("hamu")
    private val post = listOf("hamu", "1001")
    private val deep = listOf("hamu", "1001", "unpacked")
    private val ringo = listOf("ringo")

    @Test
    fun `everything is a list until chosen`() {
        assertEquals(ViewMode.LIST, ViewModes().modeFor(deep))
    }

    @Test
    fun `a folder's own choice stays with that folder only`() {
        val modes = ViewModes().setHere(post, ViewMode.GRID)
        assertEquals(ViewMode.GRID, modes.modeFor(post))
        assertEquals(ViewMode.LIST, modes.modeFor(hamu))
        assertEquals(ViewMode.LIST, modes.modeFor(deep))
    }

    @Test
    fun `applying below reaches every folder underneath and nothing beside it`() {
        val modes = ViewModes().setBelow(hamu, ViewMode.GRID)
        assertEquals(ViewMode.GRID, modes.modeFor(hamu))
        assertEquals(ViewMode.GRID, modes.modeFor(post))
        assertEquals(ViewMode.GRID, modes.modeFor(deep))
        assertEquals(ViewMode.LIST, modes.modeFor(ringo))
        assertEquals(ViewMode.LIST, modes.modeFor(root))
        assertTrue(modes.appliesBelow(hamu))
        assertFalse(modes.appliesBelow(post))
    }

    @Test
    fun `a nearer rule wins, and a single-folder override does not leak downwards`() {
        val modes = ViewModes()
            .setBelow(root, ViewMode.GRID)
            .setHere(post, ViewMode.LIST)
        assertEquals(ViewMode.GRID, modes.modeFor(hamu))
        assertEquals(ViewMode.LIST, modes.modeFor(post))
        assertEquals(ViewMode.GRID, modes.modeFor(deep))
    }

    @Test
    fun `applying below clears older choices made further down`() {
        val modes = ViewModes()
            .setHere(post, ViewMode.LIST)
            .setBelow(deep, ViewMode.GRID)
            .setBelow(hamu, ViewMode.GRID)
        assertEquals(ViewMode.GRID, modes.modeFor(post))
        assertEquals(setOf("hamu"), modes.rules.keys)
    }

    @Test
    fun `a folder whose name starts like another is not below it`() {
        val modes = ViewModes().setBelow(listOf("ham"), ViewMode.GRID)
        assertEquals(ViewMode.LIST, modes.modeFor(hamu))
    }
}
