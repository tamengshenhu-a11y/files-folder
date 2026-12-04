package su.afk.kemonos.vault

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
import su.afk.kemonos.vault.extract.Layout
import su.afk.kemonos.vault.extract.UnpackOptions
import su.afk.kemonos.vault.extract.UnpackResult
import su.afk.kemonos.vault.extract.Unpacker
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
    fun `renaming numbers the files like a post's own files, in name order`() {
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
                "0012_20260824_title_01.png",
                "0012_20260824_title_02.png",
                "0012_20260824_title_02.zip",
                "0012_20260824_title_03",
                "0012_20260824_title_04.psd",
            ),
            tree(dir),
        )
        /** Name order, numbers as numbers: 2.png, 10.png, readme, sub/a.psd. */
        assertEquals("two", File(dir, "0012_20260824_title_01.png").readText())
        assertEquals("ten", File(dir, "0012_20260824_title_02.png").readText())
        assertEquals("no extension", File(dir, "0012_20260824_title_03").readText())
        assertEquals("psd", File(dir, "0012_20260824_title_04.psd").readText())

        /** Same names every time, so a second run finds them and writes nothing. */
        val again = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.BARE, renameLikeDownloads = true)) as UnpackResult.Done
        assertEquals(0, again.written)
        assertEquals(4, again.skipped)
    }

    /** Stored deliberately out of name order, with a folder between them. */
    private val stored = listOf(
        "p/z_last_by_name.png" to "z",
        "p/b/10.png" to "b10",
        "p/C.png" to "C",
        "p/2.png" to "two",
        "p/a.png" to "a",
    )

    /** What each numbered file holds: A to Z by path, numbers as numbers, letters without case. */
    private val byName = listOf("two", "a", "b10", "C", "z")

    private fun assertNumberedByName(dir: File, base: String) {
        byName.forEachIndexed { index, text ->
            val name = "${base}_%02d.png".format(index + 1)
            assertEquals(name, text, File(dir, name).readText())
        }
    }

    @Test
    fun `zip files are numbered by name, not in the order they are stored`() {
        val dir = post()
        val entries = LinkedHashMap<String, String>()
        entries["p/z_last_by_name.png"] = "z"
        entries["__MACOSX/p/._z_last_by_name.png"] = "junk"
        entries["p/b/10.png"] = "b10"
        entries["p/Thumbs.db"] = "junk"
        entries["p/C.png"] = "C"
        entries["p/2.png"] = "two"
        entries["p/a.png"] = "a"
        val zip = plainZip(dir, "z.zip", entries)

        val result = Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.BARE, renameLikeDownloads = true))

        result as UnpackResult.Done
        assertEquals(5, result.written)
        assertNumberedByName(dir, "z")
    }

    @Test
    fun `encrypted zips are numbered by name too`() {
        val dir = post()
        val zip = encryptedZip(dir, "e.zip", "pw", EncryptionMethod.AES, LinkedHashMap(stored.toMap()))

        val result = Unpacker.unpack(zip, listOf("pw"), UnpackOptions(Layout.BARE, renameLikeDownloads = true))

        result as UnpackResult.Done
        assertNumberedByName(dir, "e")
    }

    @Test
    fun `7z files are numbered by name`() {
        val dir = post()
        val file = File(dir, "s.7z")
        SevenZOutputFile(file).use { out ->
            stored.forEach { (name, text) ->
                out.putArchiveEntry(out.createArchiveEntry(File(name), name))
                out.write(text.toByteArray())
                out.closeArchiveEntry()
            }
        }

        val result = Unpacker.unpack(file, emptyList(), UnpackOptions(Layout.BARE, renameLikeDownloads = true))

        result as UnpackResult.Done
        assertNumberedByName(dir, "s")
    }

    @Test
    fun `rar files are numbered by name`() {
        val dir = post()
        val rar = storedRar(File(dir, "r.rar"), stored)

        val result = Unpacker.unpack(rar, emptyList(), UnpackOptions(Layout.BARE, renameLikeDownloads = true))

        result as UnpackResult.Done
        assertNumberedByName(dir, "r")
    }

    @Test
    fun `the archive's own number leaves the name, other names stay whole`() {
        assertEquals("0012_20260824_title", Unpacker.postPrefixOf("0012_20260824_title_02"))
        assertEquals("0012_20260824_a_b_7", Unpacker.postPrefixOf("0012_20260824_a_b_7_03"))
        assertEquals("0000_00000000_untitled", Unpacker.postPrefixOf("0000_00000000_untitled_01"))
        assertEquals("pack_02", Unpacker.postPrefixOf("pack_02"))
        assertEquals("0012_20260824_title", Unpacker.postPrefixOf("0012_20260824_title"))
    }

    @Test
    fun `in its own folder the files sit beside nothing else`() {
        val dir = post()
        val zip = plainZip(dir, "0003_20250101_t_04.zip", mapOf("b.png" to "b", "a.png" to "a"))

        Unpacker.unpack(zip, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER, renameLikeDownloads = true)) as UnpackResult.Done

        assertEquals(listOf("0003_20250101_t_04.zip", "0003_20250101_t_04/0003_20250101_t_01.png", "0003_20250101_t_04/0003_20250101_t_02.png"), tree(dir))
        assertEquals("a", File(dir, "0003_20250101_t_04/0003_20250101_t_01.png").readText())
    }

    @Test
    fun `without renaming the original names are kept`() {
        val dir = post()
        val rar = storedRar(File(dir, "k.rar"), stored)

        val result = Unpacker.unpack(rar, emptyList(), UnpackOptions(Layout.SAME_NAME_FOLDER))

        result as UnpackResult.Done
        assertEquals(listOf("k.rar", "k/2.png", "k/C.png", "k/a.png", "k/b/10.png", "k/z_last_by_name.png"), tree(dir))
    }

    /**
     * A RAR 4 archive with the files stored uncompressed, in the given order
     * (no RAR maker on the build machine; the format is simple for stored files).
     */
    private fun storedRar(file: File, entries: List<Pair<String, String>>): File {
        val out = java.io.ByteArrayOutputStream()
        fun le(value: Long, bytes: Int, into: java.io.ByteArrayOutputStream) {
            for (i in 0 until bytes) into.write(((value shr (8 * i)) and 0xFF).toInt())
        }
        fun block(type: Int, flags: Int, body: ByteArray) {
            val header = java.io.ByteArrayOutputStream()
            header.write(type)
            le(flags.toLong(), 2, header)
            le((7 + body.size).toLong(), 2, header)
            header.write(body)
            val bytes = header.toByteArray()
            val crc = java.util.zip.CRC32().apply { update(bytes) }.value and 0xFFFF
            le(crc, 2, out)
            out.write(bytes)
        }
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
        block(0x73, 0, ByteArray(6))
        val dosTime = ((2024L - 1980) shl 25) or (1L shl 21) or (1L shl 16)
        entries.forEach { (name, text) ->
            val data = text.toByteArray()
            val rarName = name.replace('/', '\\').toByteArray(Charsets.US_ASCII)
            val body = java.io.ByteArrayOutputStream()
            le(data.size.toLong(), 4, body)
            le(data.size.toLong(), 4, body)
            body.write(2)
            le(java.util.zip.CRC32().apply { update(data) }.value, 4, body)
            le(dosTime, 4, body)
            body.write(20)
            body.write(0x30)
            le(rarName.size.toLong(), 2, body)
            le(0x20, 4, body)
            body.write(rarName)
            block(0x74, 0x8000, body.toByteArray())
            out.write(data)
        }
        block(0x7B, 0x4000, ByteArray(0))
        file.writeBytes(out.toByteArray())
        return file
    }

    @Test
    fun `renamed numbers widen past 99 and 999 files`() {
        val hundred = Unpacker.downloadStyleNames((1..120).associate { "f$it.png" to "f$it.png" }, "a")
        assertEquals("a_001.png", hundred["f1.png"])
        assertEquals("a_120.png", hundred["f120.png"])
        val thousand = Unpacker.downloadStyleNames((1..1200).associate { "f$it.png" to "f$it.png" }, "a")
        assertEquals("a_0001.png", thousand["f1.png"])
        assertEquals("a_1200.png", thousand["f1200.png"])
        assertEquals("a_01.png", Unpacker.downloadStyleNames(mapOf("x.png" to "x.png"), "a")["x.png"])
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
        assertEquals(su.afk.kemonos.vault.extract.ArchiveType.RAR, Unpacker.typeOf(File("x.part1.rar")))
        assertEquals(su.afk.kemonos.vault.extract.ArchiveType.RAR, Unpacker.typeOf(File("x.part001.rar")))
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
