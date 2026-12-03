package su.afk.kemonos.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.utils.net.AdaptiveGap

class AdaptiveGapTest {

    @Test
    fun `busy answers widen the gap, up to the limit`() {
        val gap = AdaptiveGap(baseMs = 1_300, maxMs = 6_000)
        gap.busy()
        assertEquals(1_950L, gap.currentMs())
        gap.busy()
        assertEquals(2_925L, gap.currentMs())
        repeat(10) { gap.busy() }
        assertEquals(6_000L, gap.currentMs())
    }

    @Test
    fun `a calm run brings it back towards the base, never below`() {
        val gap = AdaptiveGap(baseMs = 1_000, maxMs = 6_000, calmAfter = 2)
        gap.busy()
        assertEquals(1_500L, gap.currentMs())
        gap.went()
        assertEquals("one is not a run", 1_500L, gap.currentMs())
        gap.went()
        assertEquals(1_200L, gap.currentMs())
        repeat(100) { gap.went() }
        assertEquals(1_000L, gap.currentMs())
    }

    @Test
    fun `from the top back to the base within about 35 files`() {
        val gap = AdaptiveGap(baseMs = 1_300, maxMs = 6_000)
        repeat(10) { gap.busy() }
        var files = 0
        while (gap.currentMs() > 1_300) {
            gap.went()
            files++
        }
        assertEquals(true, files <= 40)
    }

    @Test
    fun `a busy answer starts the calm count again`() {
        val gap = AdaptiveGap(baseMs = 1_000, maxMs = 6_000, calmAfter = 2)
        gap.busy()
        gap.went()
        gap.busy()
        gap.went()
        assertEquals(2_250L, gap.currentMs())
    }
}
