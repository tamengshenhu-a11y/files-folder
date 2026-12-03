package su.afk.kemonos.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.crypto.BytesSource
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.crypto.VaultEncryptor
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.crypto.VaultReader
import su.afk.kemonos.vault.drive.DriveAuth
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.TransferMemory
import su.afk.kemonos.vault.drive.VaultDriveApi
import su.afk.kemonos.vault.drive.VaultTransfer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * The upload against a Drive on this machine ([FakeDrive]): what goes over
 * the wire decrypts to the file, each size takes the fewest requests, cuts
 * and lost answers end with exactly one whole file, and the new way against
 * the old one with the same round-trip time.
 */
class DriveUploadTest {

    private val master = MasterKey.generate()

    private class Memory : TransferMemory {
        val sessions = ConcurrentHashMap<String, String>()
        val ids = ConcurrentHashMap<String, String>()
        val heads = ConcurrentHashMap<String, ByteArray>()
        override fun session(tag: String) = sessions[tag]
        override fun setSession(tag: String, url: String) { sessions[tag] = url }
        override fun dropSession(tag: String) { sessions.remove(tag) }
        override fun id(tag: String) = ids[tag]
        override fun setId(tag: String, id: String) { ids[tag] = id }
        override fun head(tag: String) = heads[tag]
        override fun setHead(tag: String, head: ByteArray) { heads[tag] = head }
        override fun forget(tag: String) {
            sessions.remove(tag)
            ids.remove(tag)
            heads.remove(tag)
        }
    }

    private val auth = object : DriveAuth {
        override suspend fun token() = "token"
        override suspend fun invalidate(token: String) {}
    }

    private val http = OkHttpClient()

    private fun api(drive: FakeDrive) = VaultDriveApi(http, auth, base = drive.base, pause = {})

    private fun plainFile(size: Int, seed: Int): Pair<File, ByteArray> {
        val bytes = Random(seed).nextBytes(size)
        val file = File.createTempFile("plain", ".bin").apply { deleteOnExit() }
        file.writeBytes(bytes)
        return file to bytes
    }

    private fun plan(name: String, size: Int) = SealedPlan.create(master, VaultMeta(name, size.toLong(), 1_000L, null), null, size.toLong())

    private fun decrypt(sealed: ByteArray): ByteArray = VaultReader(BytesSource(sealed), master).use { reader ->
        ByteArrayOutputStream().also { reader.decryptTo(it) }.toByteArray()
    }

    private suspend fun send(transfer: VaultTransfer, tag: String, plan: SealedPlan, file: File) =
        transfer.send(tag, plan, file, "enc-$tag", "parent", mapOf("v" to "1"), 1_000L)

    @Test
    fun `a small file goes in one request`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val (file, plain) = plainFile(200_000, 1)
            val entry = send(VaultTransfer(api(drive), Memory()), "a", plan("a.jpg", plain.size), file)
            assertEquals(1, drive.count("multipart"))
            assertEquals(0, drive.count("start") + drive.count("put"))
            val stored = drive.files.getValue(entry.id)
            assertEquals("the id made ahead is the file's", entry.id, stored.meta["id"]!!.jsonPrimitive.content)
            assertEquals("enc-a", stored.meta["name"]!!.jsonPrimitive.content)
            assertArrayEquals(plain, decrypt(stored.content))
        }
    }

    @Test
    fun `a large file goes in one stream`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val (file, plain) = plainFile(3_000_000, 2)
            val entry = send(VaultTransfer(api(drive), Memory(), smallLimit = 64 * 1024), "b", plan("b.mp4", plain.size), file)
            assertEquals(1, drive.count("start"))
            assertEquals("no stop for an answer in the middle", 1, drive.count("put"))
            assertArrayEquals(plain, decrypt(drive.files.getValue(entry.id).content))
        }
    }

    @Test
    fun `a cut connection goes on from what Drive has`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val (file, plain) = plainFile(3_000_000, 3)
            drive.dropPutAfter = 1_100_000
            val entry = send(VaultTransfer(api(drive), Memory(), smallLimit = 64 * 1024), "c", plan("c.mp4", plain.size), file)
            assertEquals(1, drive.count("start"))
            assertEquals(2, drive.count("put"))
            assertEquals(1, drive.count("status"))
            assertEquals(1, drive.files.size)
            assertArrayEquals(plain, decrypt(drive.files.getValue(entry.id).content))
        }
    }

    @Test
    fun `a lost answer does not make a second file`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val (file, plain) = plainFile(50_000, 4)
            drive.loseNextCreateAnswer = true
            val entry = send(VaultTransfer(api(drive), Memory()), "d", plan("d.png", plain.size), file)
            assertEquals(1, drive.files.size)
            assertEquals(1, drive.count("multipart"))
            assertArrayEquals(plain, decrypt(drive.files.getValue(entry.id).content))
        }
    }

    @Test
    fun `after a restart the same bytes go on in the same session`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val (file, plain) = plainFile(2_500_000, 5)
            val memory = Memory()
            val first = VaultTransfer(api(drive), memory, smallLimit = 64 * 1024)
            val made = first.prepare("e", master, plain.size.toLong(), "e.mp4") { plan("e.mp4", plain.size) }
            drive.dropPutAfter = 900_000
            drive.refuseSessionRequests.set(100)
            try {
                send(first, "e", made, file)
                fail("Drive was down")
            } catch (_: DriveHttpException) {
            }
            drive.refuseSessionRequests.set(0)

            /** The app starts again: a new transfer, only what was kept. */
            val again = VaultTransfer(api(drive), memory, smallLimit = 64 * 1024)
            val kept = again.prepare("e", master, plain.size.toLong(), "e.mp4") { error("the plan should be the kept one") }
            val entry = send(again, "e", kept, file)
            assertEquals("the session went on", 1, drive.count("start"))
            assertArrayEquals(plain, decrypt(drive.files.getValue(entry.id).content))
        }
    }

    /**
     * The same files, the same round trip to Drive (25 ms an answer): the old
     * way (one file at a time, a session even for a small file, 8 MB a
     * request) against the new one. Printed, and the new one must be well
     * ahead.
     */
    @Test
    fun `the new way is much faster than the old one`() = runBlocking(Dispatchers.IO) {
        val small = List(48) { plainFile(64 * 1024, 100 + it) }
        val large = List(4) { plainFile(12 * 1024 * 1024, 200 + it) }
        val all = small + large

        val old = FakeDrive(latencyMs = 25).use { drive ->
            val transfer = VaultTransfer(api(drive), Memory(), smallLimit = 0, chunk = 8L * 1024 * 1024, useIds = false)
            val started = System.nanoTime()
            all.forEachIndexed { i, (file, plain) -> send(transfer, "o$i", plan("f$i", plain.size), file) }
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals(all.size, drive.files.size)
            println("old way: ${ms} ms, ${drive.total()} requests ${drive.requests.mapValues { it.value.get() }}")
            ms
        }

        val new = FakeDrive(latencyMs = 25).use { drive ->
            val transfer = VaultTransfer(api(drive), Memory())
            val places = Semaphore(8)
            val bigPlaces = Semaphore(4)
            val started = System.nanoTime()
            all.mapIndexed { i, (file, plain) ->
                async {
                    places.withPermit {
                        if (plain.size >= VaultTransfer.SMALL_LIMIT) bigPlaces.withPermit { send(transfer, "n$i", plan("f$i", plain.size), file) }
                        else send(transfer, "n$i", plan("f$i", plain.size), file)
                    }
                }
            }.awaitAll()
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals(all.size, drive.files.size)
            /** Every file whole, as sent at the same time. */
            drive.files.values.forEach { stored ->
                val plain = decrypt(stored.content)
                assertTrue(all.any { it.second.contentEquals(plain) })
            }
            println("new way: ${ms} ms, ${drive.total()} requests ${drive.requests.mapValues { it.value.get() }}")
            ms
        }

        /** What the old way also did: an encrypted copy of every file on the phone before sending it. */
        val copyStarted = System.nanoTime()
        all.forEach { (file, _) ->
            val copy = File.createTempFile("sealed", ".pvf")
            VaultEncryptor(master).encryptFile(file, copy, VaultMeta("x", file.length(), 0, null), null)
            copy.delete()
        }
        println("old way's encrypted copies alone: ${(System.nanoTime() - copyStarted) / 1_000_000} ms (not counted above)")
        println("speed-up: ${"%.1f".format(old.toDouble() / new)}x")
        assertTrue("new $new ms vs old $old ms", new * 3 < old)
    }
}
