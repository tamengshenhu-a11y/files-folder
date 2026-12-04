package su.afk.kemonos.vault.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLoadTest {

    @Test
    fun `warm from moderate thermal status or most of the headroom used`() {
        assertFalse(DeviceLoad.isHot(status = 0, headroom = Float.NaN))
        assertFalse(DeviceLoad.isHot(status = 1, headroom = 0.5f))
        assertTrue(DeviceLoad.isHot(status = 2, headroom = Float.NaN))
        assertTrue(DeviceLoad.isHot(status = 0, headroom = 0.85f))
    }

    @Test
    fun `lowPriority runs the block and gives its result where Android is absent`() {
        assertEquals(42, DeviceLoad.lowPriority { 42 })
    }

    @Test
    fun `notifications redraw rarer behind another app`() {
        assertTrue(DeviceLoad.notificationGapMs(visible = false) > DeviceLoad.notificationGapMs(visible = true))
    }
}
