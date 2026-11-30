package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.pawchive.storage.pathAboveDownloads

class PawStoragePathsTest {

    @Test
    fun stripsTheAppFolderAndKeepsTheLayoutUnderIt() {
        assertEquals(
            "creator/post/file.zip",
            pathAboveDownloads("KemonosPawchive/creator/post/file.zip", "KemonosPawchive"),
        )
    }

    @Test
    fun leavesAPathThatIsNotUnderTheAppFolder() {
        assertNull(pathAboveDownloads("Other/creator/file.zip", "KemonosPawchive"))
        assertNull(pathAboveDownloads("KemonosPawchive", "KemonosPawchive"))
        assertNull(pathAboveDownloads("KemonosPawchive/../secret", "KemonosPawchive"))
    }
}
