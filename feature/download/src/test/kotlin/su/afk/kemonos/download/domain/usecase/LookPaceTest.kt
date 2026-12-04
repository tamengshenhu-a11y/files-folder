package su.afk.kemonos.download.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class LookPaceTest {

    @Test
    fun `looks stay frequent while something runs`() {
        val pace = LookPace(quietAfter = 3)
        repeat(100) { assertFalse(pace.quietAfter(2)) }
    }

    @Test
    fun `a few empty looks in a row make it wait for a change`() {
        val pace = LookPace(quietAfter = 3)
        assertEquals(listOf(false, false, true, true), List(4) { pace.quietAfter(0) })
    }

    @Test
    fun `anything running brings back frequent looks`() {
        val pace = LookPace(quietAfter = 3)
        repeat(5) { pace.quietAfter(0) }
        assertFalse(pace.quietAfter(1))
        assertFalse(pace.quietAfter(0))
        assertFalse(pace.quietAfter(0))
        assertTrue(pace.quietAfter(0))
    }
}
