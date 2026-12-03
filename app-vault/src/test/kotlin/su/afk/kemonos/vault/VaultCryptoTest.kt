package su.afk.kemonos.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.crypto.BytesSource
import su.afk.kemonos.vault.crypto.LocalSeal
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.NameCipher
import su.afk.kemonos.vault.crypto.PassphraseWrap
import su.afk.kemonos.vault.crypto.VaultEncryptor
import su.afk.kemonos.vault.crypto.VaultFormat
import su.afk.kemonos.vault.crypto.VaultHead
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.crypto.VaultReader
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class VaultCryptoTest {

    private val master = MasterKey.generate()
    private val segment = 1024

    private fun encrypt(plain: ByteArray, thumb: ByteArray? = null, key: MasterKey = master): ByteArray =
        VaultEncryptor(key).encryptBytes(plain, VaultMeta("a.png", plain.size.toLong(), 1234L, "image/png"), thumb, segment)

    @Test
    fun roundTripAtSegmentEdges() {
        for (size in listOf(0, 1, segment - 1, segment, segment + 1, 3 * segment + 5)) {
            val plain = Random(size).nextBytes(size)
            val sealed = encrypt(plain)
            val header = VaultFormat.Header.parse(sealed)
            assertEquals("size $size", header.cipherSize, sealed.size.toLong())
            assertEquals(size.toLong(), header.plainSize)
            VaultReader(BytesSource(sealed), master).use { reader ->
                val out = ByteArrayOutputStream()
                reader.decryptTo(out)
                assertArrayEquals("size $size", plain, out.toByteArray())
                assertEquals(size.toLong(), reader.plainSize)
                assertEquals("a.png", reader.meta.name)
            }
        }
    }

    @Test
    fun ciphertextHidesThePlainBytes() {
        val plain = ByteArray(4 * segment) { 'A'.code.toByte() }
        val sealed = encrypt(plain)
        val run = "AAAAAAAAAAAAAAAA".toByteArray()
        assertFalse(sealed.toList().windowed(run.size).any { it.toByteArray().contentEquals(run) })
        /** Same file twice: different bytes (fresh salt and nonces). */
        assertFalse(sealed.contentEquals(encrypt(plain)))
    }

    @Test
    fun readsAtAnyPosition() {
        val plain = Random(7).nextBytes(5 * segment + 17)
        VaultReader(BytesSource(encrypt(plain)), master).use { reader ->
            val rnd = Random(3)
            repeat(200) {
                val pos = rnd.nextInt(plain.size)
                val len = rnd.nextInt(1, 3 * segment)
                val buf = ByteArray(len)
                val n = reader.read(pos.toLong(), buf, 0, len)
                val expected = minOf(len, plain.size - pos)
                assertEquals(expected, n)
                assertArrayEquals(plain.copyOfRange(pos, pos + expected), buf.copyOf(n))
            }
            assertEquals(-1, reader.read(plain.size.toLong(), ByteArray(4), 0, 4))
            val streamed = reader.inputStream().readBytes()
            assertArrayEquals(plain, streamed)
        }
    }

    @Test
    fun changedByteIsCaught() {
        val plain = Random(1).nextBytes(3 * segment)
        val sealed = encrypt(plain)
        val at = sealed.size - segment / 2
        sealed[at] = (sealed[at].toInt() xor 1).toByte()
        VaultReader(BytesSource(sealed), master).use { reader ->
            /** The first segments are still fine… */
            reader.segment(0)
            try {
                reader.segment(2)
                fail("tampered segment read")
            } catch (_: Exception) {
            }
        }
    }

    @Test
    fun cutOffOrSwappedSegmentsAreCaught() {
        val plain = Random(2).nextBytes(3 * segment)
        val sealed = encrypt(plain)
        try {
            VaultReader(BytesSource(sealed.copyOf(sealed.size - 10)), master)
            fail("truncated file opened")
        } catch (_: Exception) {
        }
        /** Swap segment 0 and 1 (same length). */
        val head = VaultHead.parse(sealed, master).header
        val start = head.contentStart.toInt()
        val len = segment + 16
        val swapped = sealed.copyOf()
        System.arraycopy(sealed, start, swapped, start + len, len)
        System.arraycopy(sealed, start + len, swapped, start, len)
        VaultReader(BytesSource(swapped), master).use { reader ->
            try {
                reader.segment(0)
                fail("swapped segment read")
            } catch (_: Exception) {
            }
        }
    }

    @Test
    fun otherKeyCannotRead() {
        val sealed = encrypt(Random(4).nextBytes(100))
        try {
            VaultReader(BytesSource(sealed), MasterKey.generate())
            fail("read with another key")
        } catch (_: Exception) {
        }
    }

    @Test
    fun headAloneGivesMetaAndThumbnail() {
        val thumb = Random(5).nextBytes(3000)
        val sealed = encrypt(Random(6).nextBytes(10 * segment), thumb)
        val need = VaultHead.lengthNeeded(sealed.copyOf(VaultFormat.HEADER_SIZE))
        val head = VaultHead.parse(sealed.copyOf(need), master)
        assertEquals("a.png", head.meta.name)
        assertEquals(10L * segment, head.meta.size)
        assertEquals(1234L, head.meta.modified)
        assertArrayEquals(thumb, head.thumbnail)
        assertTrue(VaultFormat.looksLike(sealed))
        assertNull(VaultHead.parse(encrypt(ByteArray(3)), master).thumbnail)
    }

    @Test
    fun namesAreDeterministicAndPrivate() {
        val names = NameCipher(master)
        for (name in listOf("作者名", "0012_20260824_タイトル_01.zip", "a", "", "a/b\\c:*?\"<>|", "😀".repeat(40))) {
            val enc = names.encrypt(name)
            assertEquals(enc, names.encrypt(name))
            assertTrue(NameCipher.looksEncrypted(enc))
            /** Short names ("a") turn up in any base64 text by chance: only real names are checked. */
            assertFalse(name.length >= 4 && enc.contains(name))
            assertTrue(enc.all { it.isLetterOrDigit() || it in "-_." })
            assertEquals(name, names.decrypt(enc))
        }
        assertNotEquals(names.encrypt("a"), names.encrypt("b"))
        assertNull(NameCipher(MasterKey.generate()).decrypt(names.encrypt("作者名")))
        val enc = names.encrypt("作者名")
        val damaged = enc.dropLast(2) + (if (enc.last() == 'A') "BB" else "AA")
        assertNull(names.decrypt(damaged))
        assertNull(names.decrypt("plain.txt"))
    }

    @Test
    fun passphraseWrapsTheMasterKey() {
        val wrapped = PassphraseWrap.wrap(master, "correct horse".toCharArray(), "vault-1", iterations = 2_000)
        val decoded = PassphraseWrap.decode(PassphraseWrap.encode(wrapped))!!
        val back = PassphraseWrap.unwrap(decoded, "correct horse".toCharArray())!!
        /** The unwrapped key reads what the original wrote. */
        val sealed = encrypt("hello".toByteArray())
        VaultReader(BytesSource(sealed), back).use { assertEquals("hello", it.inputStream().readBytes().decodeToString()) }
        assertNull(PassphraseWrap.unwrap(decoded, "wrong horse".toCharArray()))
        assertNull(PassphraseWrap.unwrap(decoded.copy(vaultId = "vault-2"), "correct horse".toCharArray()))
        assertTrue(PassphraseWrap.encode(wrapped).decodeToString().contains("vault-1"))
        assertFalse(PassphraseWrap.encode(wrapped).decodeToString().contains("correct horse"))
        assertTrue(PassphraseWrap.problemWith("short") != null)
        assertNull(PassphraseWrap.problemWith("long enough"))
    }

    @Test
    fun localSealNeedsTheSameKeyAndPurpose() {
        val sealed = LocalSeal.seal(master, "index", "名前".toByteArray())
        assertEquals("名前", LocalSeal.open(master, "index", sealed)!!.decodeToString())
        assertNull(LocalSeal.open(master, "other", sealed))
        assertNull(LocalSeal.open(MasterKey.generate(), "index", sealed))
    }
}
