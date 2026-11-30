package su.afk.kemonos.browseextract

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import su.afk.kemonos.browseextract.extract.Layout
import su.afk.kemonos.browseextract.extract.UnpackOptions
import su.afk.kemonos.browseextract.extract.UnpackResult
import su.afk.kemonos.browseextract.extract.Unpacker
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UnpackerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun post(): File = tmp.newFolder("creator", "1234")

    private fun plainZip(dir: File, name: String, entries: Map<String, String>, charset: Charset = Charsets.UTF_8): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream(), charset).use { zip ->
            entries.forEach { (path, text) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun encryptedZip(dir: File, name: String, password: String, method: EncryptionMethod, entries: Map<String, String>): File {
        val file = File(dir, name)
        ZipFile(file, password.toCharArray()).use { zip ->
            entries.forEach { (path, text) ->
                val params = ZipParameters().apply {
                    isEncryptFiles = true
                    encryptionMethod = method
                    if (method == EncryptionMethod.AES) aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    fileNameInZip = path
                }
                zip.addStream(ByteArrayInputStream(text.toByteArray()), params)
            }
        }
        return file
    }

    private fun tree(dir: File): List<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.sorted().toList()

    @Test
    fun `plain zip goes into a folder named like the archive, wrapper folder removed`() {
        val dir = post()
        val zip = plainZip(dir, "0012_20260824_title_01.zip", mapOf(
            "title/a.png" to "A",
            "title/sub/b.png" to "B",
        ))

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER))

        result as UnpackResult.Done
        assertEquals(2, result.written)
        assertEquals("", result.password)
        assertEquals(File(dir, "0012_20260824_title_01").absoluteFile, result.target.absoluteFile)
        assertEquals(
            listOf("0012_20260824_title_01.zip", "0012_20260824_title_01/a.png", "0012_20260824_title_01/sub/b.png"),
            tree(dir),
        )
    }

    @Test
    fun `bare layout writes next to the archive and flatten drops inner folders`() {
        val dir = post()
        val zip = plainZip(dir, "w.zip", mapOf(
            "w/w/psd/x.psd" to "X",
            "w/w/png/y.png" to "Y",
            "w/w/png/sub/x.psd" to "X2",
        ))

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.BARE, flatten = true, deleteArchive = true))

        result as UnpackResult.Done
        assertEquals(3, result.written)
        assertFalse("archive deleted", zip.exists())
        assertEquals(listOf("x (2).psd", "x.psd", "y.png"), tree(dir))
    }

    @Test
    fun `renaming follows the downloader's archive-entry names`() {
        val dir = post()
        val zip = plainZip(dir, "0012_20260824_title_02.zip", mapOf(
            "pack/10.png" to "ten",
            "pack/2.png" to "two",
            "pack/sub/a.psd" to "psd",
            "pack/readme" to "no extension",
        ))

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.BARE, renameLikeDownloads = true))

        result as UnpackResult.Done
        assertEquals(
            listOf(
                "0012_20260824_title_02(001).png",
                "0012_20260824_title_02(002).png",
                "0012_20260824_title_02(003)",
                "0012_20260824_title_02(004).psd",
                "0012_20260824_title_02.zip",
            ),
            tree(dir),
        )
        /** Natural order: "2.png" is (001), "10.png" is (002). */
        assertEquals("two", File(dir, "0012_20260824_title_02(001).png").readText())
        assertEquals("ten", File(dir, "0012_20260824_title_02(002).png").readText())

        /** Same names every time, so a second run finds them and writes nothing. */
        val again = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.BARE, renameLikeDownloads = true)) as UnpackResult.Done
        assertEquals(0, again.written)
        assertEquals(4, again.skipped)
    }

    @Test
    fun `renamed numbers widen past 999 files`() {
        val names = (1..1200).associate { "f$it.png" to "f$it.png" }
        val renamed = Unpacker.downloadStyleNames(names, "a")
        assertEquals("a(0001).png", renamed["f1.png"])
        assertEquals("a(1200).png", renamed["f1200.png"])
    }

    @Test
    fun `junk entries from other systems are skipped`() {
        val dir = post()
        val zip = plainZip(dir, "j.zip", mapOf(
            "__MACOSX/._a.png" to "junk",
            "a.png" to "A",
            ".DS_Store" to "junk",
            "Thumbs.db" to "junk",
        ))

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER))

        result as UnpackResult.Done
        assertEquals(1, result.written)
        assertEquals(listOf("j.zip", "j/a.png"), tree(dir))
    }

    @Test
    fun `aes zip opens with the right candidate and never writes with a wrong one`() {
        val dir = post()
        val zip = encryptedZip(dir, "p.zip", "k3n6a", EncryptionMethod.AES, mapOf("a.png" to "AAAA", "b.png" to "B"))

        val wrong = Unpacker.unpack(zip, listOf("nope", "also-wrong"), UnpackOptions())
        assertEquals(UnpackResult.NeedsPassword(2), wrong)
        assertEquals(listOf("p.zip"), tree(dir))

        val right = Unpacker.unpack(zip, listOf("nope", "k3n6a"), UnpackOptions())
        right as UnpackResult.Done
        assertEquals("k3n6a", right.password)
        assertEquals(listOf("p.zip", "p/a.png", "p/b.png"), tree(dir))
        assertEquals("AAAA", File(dir, "p/a.png").readText())
    }

    @Test
    fun `zipcrypto wrong passwords are rejected through the checksum`() {
        val dir = post()
        val zip = encryptedZip(dir, "z.zip", "right", EncryptionMethod.ZIP_STANDARD,
            (1..5).associate { "f$it.txt" to "content $it ".repeat(50) })
        /** Many wrong ones: ZipCrypto's one-byte check lets about one in 256 through to the checksum. */
        val wrongs = (1..600).map { "wrong$it" }

        val result = Unpacker.unpack(zip, wrongs + "right", UnpackOptions())

        result as UnpackResult.Done
        assertEquals("right", result.password)
        assertEquals(5, result.written)
        assertTrue(tree(dir).none { it.endsWith(Unpacker.PARTIAL_SUFFIX) })
    }

    @Test
    fun `shift_jis names without the utf-8 flag are decoded`() {
        val dir = post()
        val sjis = Charset.forName("windows-31j")
        val zip = plainZip(dir, "jp.zip", mapOf("差分/立ち絵_01.png" to "A", "差分/表情.png" to "B"), sjis)

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER))

        result as UnpackResult.Done
        assertEquals(listOf("jp.zip", "jp/立ち絵_01.png", "jp/表情.png"), tree(dir))
    }

    @Test
    fun `utf-8 names stay as they are`() {
        val dir = post()
        val zip = plainZip(dir, "u.zip", mapOf("イラスト/線画.png" to "A", "イラスト/色.png" to "B"))

        Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER)) as UnpackResult.Done

        assertEquals(listOf("u.zip", "u/線画.png", "u/色.png"), tree(dir))
    }

    @Test
    fun `unpacking twice keeps same-size files and never overwrites different ones`() {
        val dir = post()
        val zip = plainZip(dir, "t.zip", mapOf("a.png" to "AAAA", "b.png" to "BB"))
        Unpacker.unpack(zip, emptyList(), UnpackOptions()) as UnpackResult.Done
        File(dir, "t/b.png").writeText("edited by hand")

        val again = Unpacker.unpack(zip, emptyList(), UnpackOptions()) as UnpackResult.Done

        assertEquals(1, again.skipped)
        assertEquals(1, again.written)
        assertEquals("edited by hand", File(dir, "t/b.png").readText())
        assertEquals("BB", File(dir, "t/b (2).png").readText())
    }

    @Test
    fun `paths that climb out of the target are dropped`() {
        val dir = post()
        val zip = plainZip(dir, "evil.zip", mapOf("../../outside.txt" to "X", "ok.txt" to "Y"))

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER))

        result as UnpackResult.Done
        assertEquals(1, result.written)
        assertFalse(File(tmp.root, "outside.txt").exists())
        assertFalse(File(dir.parentFile, "outside.txt").exists())
    }

    @Test
    fun `plain 7z unpacks`() {
        val dir = post()
        val file = File(dir, "s.7z")
        SevenZOutputFile(file).use { out ->
            listOf("s/a.png" to "A", "s/b/c.png" to "C").forEach { (name, text) ->
                val entry = out.createArchiveEntry(File(name), name)
                out.putArchiveEntry(entry)
                out.write(text.toByteArray())
                out.closeArchiveEntry()
            }
        }

        val result = Unpacker.unpack(file, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER))

        result as UnpackResult.Done
        assertEquals(listOf("s.7z", "s/a.png", "s/b/c.png"), tree(dir))
    }

    /** Made with 7-Zip: `7z a -t7z -pk3n6a [-mhe=on]`, holding work/png/a.txt and work/立ち絵.txt. */
    private fun fixture(name: String): File {
        val dir = post()
        val out = File(dir, name)
        javaClass.getResourceAsStream("/archives/$name")!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Test
    fun `encrypted 7z needs the password and opens with it`() {
        for (name in listOf("locked.7z", "locked-headers.7z")) {
            val archive = fixture(name)
            val dir = archive.parentFile!!
            assertEquals(name, true, Unpacker.isEncrypted(archive))

            val wrong = Unpacker.unpack(archive, listOf("bad", "worse"), UnpackOptions())
            assertTrue("$name: $wrong", wrong is UnpackResult.NeedsPassword)
            assertEquals(name, listOf(name), tree(dir))

            val right = Unpacker.unpack(archive, listOf("bad", "k3n6a"), UnpackOptions(Layout.SAME_NAME_FOLDER))
            right as UnpackResult.Done
            assertEquals("k3n6a", right.password)
            val folder = name.removeSuffix(".7z")
            assertEquals(listOf(name, "$folder/png/a.txt", "$folder/立ち絵.txt"), tree(dir))
            tmp.root.listFiles()!!.forEach { it.deleteRecursively() }
        }
    }

    @Test
    fun `encryption is detected without a password`() {
        val dir = post()
        val locked = encryptedZip(dir, "l.zip", "pw", EncryptionMethod.AES, mapOf("a" to "A"))
        val open = plainZip(dir, "o.zip", mapOf("a" to "A"))

        assertEquals(true, Unpacker.isEncrypted(locked))
        assertEquals(false, Unpacker.isEncrypted(open))
    }

    @Test
    fun `rar5 is reported as unsupported instead of failing silently`() {
        val dir = post()
        val fake = File(dir, "new.rar")
        fake.writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, 0, 0, 0))

        val result = Unpacker.unpack(fake, emptyList(), UnpackOptions())

        assertTrue(result is UnpackResult.Unsupported)
    }

    @Test
    fun `rar volumes are opened through the first one only`() {
        assertEquals(null, Unpacker.typeOf(File("x.part2.rar")))
        assertEquals(null, Unpacker.typeOf(File("x.part02.rar")))
        assertEquals(su.afk.kemonos.browseextract.extract.ArchiveType.RAR, Unpacker.typeOf(File("x.part1.rar")))
        assertEquals(su.afk.kemonos.browseextract.extract.ArchiveType.RAR, Unpacker.typeOf(File("x.part001.rar")))
        assertEquals("x", Unpacker.baseName(File("x.part1.rar")))
    }

    @Test
    fun `plan peels nested wrappers but keeps a real top level`() {
        assertEquals(
            mapOf("a/b/1.png" to "1.png", "a/b/2.png" to "2.png"),
            Unpacker.planPaths(listOf("a/b/1.png", "a/b/2.png"), flatten = false),
        )
        assertEquals(
            mapOf("a/1.png" to "a/1.png", "b/2.png" to "b/2.png"),
            Unpacker.planPaths(listOf("a/1.png", "b/2.png"), flatten = false),
        )
        assertEquals(
            mapOf("one.png" to "one.png"),
            Unpacker.planPaths(listOf("one.png"), flatten = false),
        )
    }

    @Test
    fun `names Android refuses are made safe`() {
        assertEquals("a_b_c", Unpacker.sanitizeSegment("a:b?c"))
        assertEquals("_", Unpacker.sanitizeSegment("..."))
    }
}
