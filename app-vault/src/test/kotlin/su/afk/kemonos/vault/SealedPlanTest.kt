package su.afk.kemonos.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.crypto.BytesSource
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.crypto.VaultFormat
import su.afk.kemonos.vault.crypto.VaultFormatException
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.crypto.VaultReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random

/**
 * The upload encrypts while it sends, and after a cut makes the rest again
 * from the plan: those bytes must be exactly the ones a whole encryption
 * gives, or the file on Drive would not open.
 */
class SealedPlanTest {

    private val master = MasterKey.generate()
    private val segment = 1024

    private fun plainFile(size: Int, seed: Int): Pair<File, ByteArray> {
        val bytes = Random(seed).nextBytes(size)
        val file = File.createTempFile("plain", ".bin").apply { deleteOnExit() }
        file.writeBytes(bytes)
        return file to bytes
    }

    private fun plan(size: Int, thumb: ByteArray? = null) =
        SealedPlan.create(master, VaultMeta("a.jpg", size.toLong(), 1234L, "image/jpeg"), thumb, size.toLong(), segment)

    private fun whole(plan: SealedPlan, plain: ByteArray): ByteArray =
        ByteArrayOutputStream().also { plan.writeAll(plain.inputStream(), it) }.toByteArray()

    private fun range(plan: SealedPlan, file: File, from: Long, until: Long): ByteArray =
        ByteArrayOutputStream().also { out -> RandomAccessFile(file, "r").use { plan.writeRange(it, from, until, out) } }.toByteArray()

    @Test
    fun `any range is the same bytes as the whole file`() {
        for (size in listOf(0, 1, segment - 1, segment, segment + 1, 3 * segment + 5, 10 * segment)) {
            val (file, plain) = plainFile(size, size)
            val plan = plan(size, thumb = Random(7).nextBytes(300))
            val all = whole(plan, plain)
            assertEquals("size $size", plan.cipherSize, all.size.toLong())
            val random = Random(size + 1)
            val cuts = listOf(0L, 1L, plan.head.size.toLong() - 1, plan.head.size.toLong(), plan.head.size + 1L, all.size - 1L, all.size.toLong()) +
                List(20) { random.nextLong(0, all.size + 1L) }
            for (from in cuts.filter { it in 0..all.size.toLong() }) {
                val part = range(plan, file, from, all.size.toLong())
                assertArrayEquals("size $size from $from", all.copyOfRange(from.toInt(), all.size), part)
                val until = random.nextLong(from, all.size + 1L)
                assertArrayEquals("size $size $from..$until", all.copyOfRange(from.toInt(), until.toInt()), range(plan, file, from, until))
            }
            VaultReader(BytesSource(all), master).use { reader ->
                val out = ByteArrayOutputStream()
                reader.decryptTo(out)
                assertArrayEquals("size $size", plain, out.toByteArray())
                assertEquals("a.jpg", reader.meta.name)
            }
        }
    }

    @Test
    fun `a plan kept across a restart gives the same bytes`() {
        val size = 5 * segment + 17
        val (file, plain) = plainFile(size, 3)
        val first = plan(size)
        val again = SealedPlan.of(master, first.head)
        assertEquals("a.jpg", again.meta.name)
        val sentBefore = range(first, file, 0, 2_000)
        val sentAfter = range(again, file, 2_000, first.cipherSize)
        assertArrayEquals(whole(first, plain), sentBefore + sentAfter)
    }

    @Test
    fun `a new plan never repeats another's bytes`() {
        val size = 3 * segment
        val (_, plain) = plainFile(size, 4)
        val a = whole(plan(size), plain)
        val b = whole(plan(size), plain)
        assertEquals(a.size, b.size)
        val head = VaultFormat.HEADER_SIZE
        assertEquals(false, a.copyOfRange(head, a.size).contentEquals(b.copyOfRange(head, b.size)))
    }

    @Test
    fun `a head of another vault or a changed file is refused`() {
        val size = 2 * segment
        val (file, _) = plainFile(size, 5)
        val plan = plan(size)
        try {
            SealedPlan.of(MasterKey.generate(), plan.head)
            fail("another vault's head opened")
        } catch (_: VaultFormatException) {
        }
        file.appendBytes(byteArrayOf(1))
        try {
            range(plan, file, 0, plan.cipherSize)
            fail("a file that grew was encrypted")
        } catch (_: IOException) {
        }
    }
}
