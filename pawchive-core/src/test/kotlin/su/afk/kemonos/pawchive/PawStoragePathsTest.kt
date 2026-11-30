package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.pawchive.storage.pathAboveDownloads
import su.afk.kemonos.pawchive.storage.relativeUnder
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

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

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `a staged file is found under its staging root and nowhere else`() {
        val staging = tmp.newFolder("Android", "data", "app", "files", "staging")
        val file = File(staging, "Pawchiv/hamu/1001/0001_20260301_t_01.png")
        assertEquals("Pawchiv/hamu/1001/0001_20260301_t_01.png".replace('/', File.separatorChar), relativeUnder(staging, file))
        assertNull(relativeUnder(tmp.newFolder("Download"), file))
        assertNull("a sibling folder that only starts the same", relativeUnder(File(tmp.root, "Android/data/app/files/stag"), file))
        assertNull(relativeUnder(staging, File(staging, "../escape.png")))
    }

    @Test
    fun `moving never overwrites a different file and folds an identical one`() {
        val into = tmp.newFolder("Pawchiv")
        val existing = File(into, "hamu/a.png").apply { parentFile!!.mkdirs(); writeText("already here") }

        val same = File(tmp.root, "s1.png").apply { writeText("already here") }
        assertEquals(existing, PawStorage.moveWithoutOverwrite(same, existing))
        assertEquals(false, same.exists())

        val different = File(tmp.root, "s2.png").apply { writeText("another picture") }
        val moved = PawStorage.moveWithoutOverwrite(different, existing)!!
        assertEquals("a (2).png", moved.name)
        assertEquals("already here", existing.readText())
        assertEquals("another picture", moved.readText())
    }
}