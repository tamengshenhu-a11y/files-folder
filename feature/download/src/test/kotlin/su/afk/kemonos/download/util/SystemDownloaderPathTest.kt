package su.afk.kemonos.download.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemDownloaderPathTest {

    private val dataDir = "/data/user/0/su.afk.pfile.vault"

    @Test
    fun `the app's internal storage is refused, as the system downloader refuses it`() {
        /** Shaped like the path of the "Unsupported path" error in Pfile vault 0.1.9. */
        assertFalse(
            systemDownloaderCanWrite(
                "/data/data/su.afk.pfile.vault/no_backup/staging/Pfile vault/creator/1234/0000_20261202_sample + extra variations_01.zip",
                dataDir,
            )
        )
        assertFalse(systemDownloaderCanWrite("$dataDir/no_backup/staging/a/b.zip", dataDir))
        assertFalse(systemDownloaderCanWrite(dataDir, dataDir))
    }

    @Test
    fun `shared storage and the app's external folder are allowed`() {
        assertTrue(systemDownloaderCanWrite("/storage/emulated/0/Download/Kemonos/a.zip", dataDir))
        assertTrue(systemDownloaderCanWrite("/storage/emulated/0/Android/data/su.afk.pfile.vault/files/staging/a.zip", dataDir))
        /** A sibling whose name only starts like the app's folder. */
        assertTrue(systemDownloaderCanWrite("/storage/emulated/0/su.afk.pfile.vault2/a.zip", "/storage/emulated/0/su.afk.pfile.vault"))
    }
}
