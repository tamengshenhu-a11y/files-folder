package su.afk.kemonos.download.presenter

import android.app.DownloadManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.download.api.SourceFailure
import su.afk.kemonos.download.presenter.model.DownloadUiItem

/** A row whose file the source does not have is not offered again. */
class GoneRowTest {

    private fun failed(reason: Int) = DownloadUiItem(
        downloadId = 1L,
        title = "sample.png",
        status = DownloadManager.STATUS_FAILED,
        reasonCode = reason,
        bytesDownloaded = 0L,
        totalBytes = -1L,
        speedBytesPerSec = 0L,
        mediaType = null,
        remoteUri = "https://files.example.test/data/aa/aa/sample.png",
        localUri = null,
        lastModifiedMs = null,
    )

    @Test
    fun `a missing file cannot be restarted`() {
        listOf(404, 410).forEach { reason ->
            val row = failed(reason)
            assertTrue(row.isGone)
            assertFalse(row.isRestartable)
        }
    }

    @Test
    fun `a file that failed for now can`() {
        listOf(429, 503, DownloadManager.ERROR_HTTP_DATA_ERROR, SourceFailure.LIMITED, SourceFailure.NEEDS_ACCOUNT).forEach { reason ->
            val row = failed(reason)
            assertFalse(row.isGone)
            assertTrue(row.isRestartable)
        }
    }
}
