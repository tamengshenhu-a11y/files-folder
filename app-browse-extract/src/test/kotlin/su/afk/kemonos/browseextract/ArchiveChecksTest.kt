package su.afk.kemonos.browseextract

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import su.afk.kemonos.browseextract.extract.ArchiveChecks
import su.afk.kemonos.browseextract.extract.ArchiveStatus
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveChecksTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun counting(): Pair<ArchiveChecks, () -> Int> {
        var looks = 0
        val checks = ArchiveChecks { file -> looks++; ArchiveChecks.lookAt(file) }
        return checks to { looks }
    }

    private fun plainZip(name: String): File {
        val file = File(tmp.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("a.txt"))
            zip.write("a".toByteArray())
            zip.closeEntry()
        }
        return file
    }

    private fun lockedZip(name: String): File {
        val source = tmp.newFile("inside-$name.txt").apply { writeText("secret") }
        val file = File(tmp.root, name)
        ZipFile(file, "pw".toCharArray()).use { zip ->
            zip.addFile(source, ZipParameters().apply { isEncryptFiles = true; encryptionMethod = EncryptionMethod.ZIP_STANDARD })
        }
        return file
    }

    @Test
    fun `an unchanged archive is opened once`() {
        val (checks, looks) = counting()
        val zip = lockedZip("locked.zip")
        assertEquals(ArchiveStatus.LOCKED, checks.statusOf(zip))
        assertEquals(ArchiveStatus.LOCKED, checks.statusOf(zip))
        assertEquals(ArchiveStatus.LOCKED, checks.statusOf(zip, zip.length(), zip.lastModified()))
        assertEquals(1, looks())
    }

    @Test
    fun `a changed archive is opened again`() {
        val (checks, looks) = counting()
        val zip = plainZip("open.zip")
        assertEquals(ArchiveStatus.OPEN, checks.statusOf(zip))
        /** Replaced by a locked one under the same name, as a finished re-download would. */
        lockedZip("other.zip").copyTo(zip, overwrite = true)
        zip.setLastModified(zip.lastModified() + 5_000)
        assertEquals(ArchiveStatus.LOCKED, checks.statusOf(zip))
        assertEquals(2, looks())
    }

    @Test
    fun `an archive still being written is looked at again once it grows`() {
        val (checks, looks) = counting()
        val zip = File(tmp.root, "partial.zip").apply { writeBytes(byteArrayOf(0x50, 0x4b)) }
        assertEquals(ArchiveStatus.UNREADABLE, checks.statusOf(zip, size = 2, modified = 1_000))
        assertEquals(ArchiveStatus.UNREADABLE, checks.statusOf(zip, size = 2, modified = 1_000))
        plainZip("partial.zip")
        assertEquals(ArchiveStatus.OPEN, checks.statusOf(zip, size = zip.length(), modified = 2_000))
        assertEquals(2, looks())
    }
}
