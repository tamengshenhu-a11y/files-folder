package su.afk.kemonos.download.util

import android.app.DownloadManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSlotTest {

    @Test
    fun failedDownloadReleasesItsSlot() {
        assertTrue(statusOccupiesDownloadSlot(DownloadManager.STATUS_RUNNING))
        assertTrue(statusOccupiesDownloadSlot(DownloadManager.STATUS_PENDING))
        assertFalse(statusOccupiesDownloadSlot(DownloadManager.STATUS_FAILED))
        assertFalse(statusOccupiesDownloadSlot(DownloadManager.STATUS_PAUSED))

        val cap = 5
        assertFalse(hasDownloadRoom(running = cap, outstanding = cap, cap = cap, maxOutstanding = 25))
        assertTrue(hasDownloadRoom(running = cap - 1, outstanding = cap - 1, cap = cap, maxOutstanding = 25))
    }
}
