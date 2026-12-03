package su.afk.kemonos.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.crypto.BytesSource
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.PackPlan
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.crypto.VaultHead
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.crypto.VaultPack
import su.afk.kemonos.vault.crypto.VaultReader
import su.afk.kemonos.vault.drive.DriveAuth
import su.afk.kemonos.vault.drive.DriveEntry
import su.afk.kemonos.vault.drive.DriveLimits
import su.afk.kemonos.vault.drive.PackUpload
import su.afk.kemonos.vault.drive.TransferMemory
import su.afk.kemonos.vault.drive.VaultDriveApi
import su.afk.kemonos.vault.drive.VaultTransfer
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/**
 * Packs of small files ([VaultPack]): every member comes back whole from the
 * pack's bytes and from ranges of it, the directory fits Drive's properties,
 * deletions are kept, and many small files go up many times faster than one
 * file each while Drive never says "too fast".
 */
class PackTest {

    private val master = MasterKey.generate()

    private val auth = object : DriveAuth {
        override suspend fun token() = "token"
        override suspend fun invalidate(token: String) {}
    }

    private val http = OkHttpClient()

    private fun api(drive: FakeDrive, limits: DriveLimits = DriveLimits(), pause: suspend (Long) -> Unit = {}) =
        VaultDriveApi(http, auth, base = drive.base, pause = pause, limits = limits)

    /** No session is kept: packs never resume across a restart, singles here never need to. */
    private object NoMemory : TransferMemory {
        override fun session(tag: String): String? = null
        override fun setSession(tag: String, url: String) {}
        override fun dropSession(tag: String) {}
        override fun id(tag: String): String? = null
        override fun setId(tag: String, id: String) {}
        override fun head(tag: String): ByteArray? = null
        override fun setHead(tag: String, head: ByteArray) {}
        override fun forget(tag: String) {}
    }

    private class Small(val name: String, val file: File, val plain: ByteArray, val plan: SealedPlan)

    private fun small(name: String, size: Int, seed: Int, thumb: ByteArray? = null): Small {
        val bytes = Random(seed).nextBytes(size)
        val file = File.createTempFile("small", ".bin").apply { deleteOnExit() }
        file.writeBytes(bytes)
        val plan = SealedPlan.create(master, VaultMeta(name, size.toLong(), 1_700_000_000_000L + seed * 1000L, "image/jpeg"), thumb, size.toLong())
        return Small(name, file, bytes, plan)
    }

    private fun decrypt(sealed: ByteArray): ByteArray = VaultReader(BytesSource(sealed), master).use { reader ->
        ByteArrayOutputStream().also { reader.decryptTo(it) }.toByteArray()
    }

    private fun bytesOf(pack: PackPlan): ByteArray = ByteArrayOutputStream().also { pack.writeRange(0, pack.length, it) }.toByteArray()

    @Test
    fun `every member comes back whole from the pack`() {
        val smalls = List(25) { small("p$it.jpg", Random(it).nextInt(0, 700_000), it, thumb = Random(it).nextBytes(5_000)) }
        val pack = PackPlan.build(master, smalls.map { it.plan to it.file })
        assertEquals(25, pack.plans.size)
        val bytes = bytesOf(pack)
        assertEquals(pack.length, bytes.size.toLong())

        /** The directory in the file is the one in the properties. */
        val dirLength = VaultPack.directoryLength(bytes.copyOfRange(0, VaultPack.HEADER_SIZE))
        val inFile = bytes.copyOfRange(VaultPack.HEADER_SIZE, VaultPack.HEADER_SIZE + dirLength)
        assertArrayEquals(pack.sealedDirectory, inFile)
        val directory = VaultPack.open(master, VaultPack.fromProperties(VaultPack.toProperties(inFile))!!)
        assertEquals(pack.length, directory.length)

        smalls.forEachIndexed { i, s ->
            val m = directory.members[i]
            assertEquals(s.name, m.name)
            assertEquals(s.plain.size.toLong(), m.size)
            assertEquals(s.plan.meta.modified, m.modified)
            /** Head i ‖ content i is the member as a vault file of its own. */
            val head = bytes.copyOfRange(directory.headStart(i).toInt(), directory.headStart(i).toInt() + m.headLength)
            val content = bytes.copyOfRange(directory.contentStart(i).toInt(), (directory.contentStart(i) + directory.contentLength(i)).toInt())
            val member = head + content
            assertEquals(directory.memberLength(i), member.size.toLong())
            assertArrayEquals(s.plain, decrypt(member))
            val parsed = VaultHead.parse(head, master)
            assertEquals(s.name, parsed.meta.name)
            assertArrayEquals(Random(i).nextBytes(5_000), parsed.thumbnail)
        }

        /** Any range of the pack is the same bytes, made on its own. */
        val rng = Random(9)
        repeat(200) {
            val a = rng.nextLong(0, pack.length)
            val b = rng.nextLong(a, pack.length + 1)
            val part = ByteArrayOutputStream().also { pack.writeRange(a, b, it) }.toByteArray()
            assertArrayEquals(bytes.copyOfRange(a.toInt(), b.toInt()), part)
        }
    }

    @Test
    fun `another vault's key opens no directory and damage is caught`() {
        val smalls = List(3) { small("x$it.png", 1_000, it) }
        val pack = PackPlan.build(master, smalls.map { it.plan to it.file })
        try {
            VaultPack.open(MasterKey.generate(), pack.sealedDirectory)
            fail("opened with another key")
        } catch (_: Exception) {
        }
        val damaged = pack.sealedDirectory.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        try {
            VaultPack.open(master, damaged)
            fail("damage not caught")
        } catch (_: Exception) {
        }
    }

    @Test
    fun `the directory always fits Drive's properties`() {
        /** Long Japanese names (3 bytes a letter, all different) do not fit 100 to a pack: the pack is cut where they stop fitting. */
        val letters = Random(5)
        val long = List(100) { small(String(CharArray(30) { (0x4E00 + letters.nextInt(0, 20_000)).toChar() }) + "_$it.jpg", 100, it) }
        val pack = PackPlan.build(master, long.map { it.plan to it.file })
        assertTrue("${pack.plans.size} members", pack.plans.size in 2 until 100)
        val properties = VaultPack.toProperties(pack.sealedDirectory)
        assertTrue(properties.size <= VaultPack.DIRECTORY_PROPERTIES)
        /** Drive: key and value at most 124 bytes; at most 30 private properties with pv, pk and px. */
        properties.forEach { (k, v) -> assertTrue("$k ${v.length}", (k + v).toByteArray().size <= 124) }
        val deleted = VaultPack.deletedProperty((0 until VaultPack.MAX_MEMBERS).toSet())
        assertTrue((VaultPack.DELETED_PROPERTY + deleted).length <= 124)
        assertTrue(properties.size + 3 <= 30)
        println("long Japanese names: ${pack.plans.size} to a pack, ${properties.size} properties")

        /** Camera names: 100 to a pack. */
        val camera = List(100) { small("IMG_20261203_${100_000 + it * 37}.jpg", 100, it) }
        val full = PackPlan.build(master, camera.map { it.plan to it.file })
        assertEquals(100, full.plans.size)
        println("camera names: 100 to a pack in ${VaultPack.toProperties(full.sealedDirectory).size} properties (${full.sealedDirectory.size} bytes sealed)")

        /** The bytes cap cuts a pack too. */
        val big = List(10) { small("b$it.bin", 1_000_000, it) }
        assertEquals(3, PackPlan.build(master, big.map { it.plan to it.file }, maxBytes = 3_500_000).plans.size)
    }

    @Test
    fun `deleted members are kept in one property`() {
        val sets = listOf(emptySet(), setOf(0), setOf(7, 8, 63), (0 until 100).toSet(), setOf(99))
        sets.forEach { set ->
            val text = VaultPack.deletedProperty(set)
            assertEquals(set, VaultPack.deletedOf(mapOf(VaultPack.DELETED_PROPERTY to text)))
        }
        assertEquals(emptySet<Int>(), VaultPack.deletedOf(emptyMap()))
        assertEquals("pk1~7", VaultPack.memberId("pk1", 7))
        assertEquals("pk1" to 7, VaultPack.splitId("pk1~7"))
        assertNull(VaultPack.splitId("1AbCdEf_-x"))
    }

    @Test
    fun `a pack on Drive gives back each member by ranges`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val api = api(drive)
            val transfer = VaultTransfer(api, NoMemory)
            val smalls = List(40) { small("r$it.jpg", Random(it).nextInt(1, 300_000), it, thumb = Random(it).nextBytes(3_000)) }
            val pack = PackPlan.build(master, smalls.map { it.plan to it.file })
            val properties = mapOf("pv" to "vault", "pk" to "p") + VaultPack.toProperties(pack.sealedDirectory)
            val entry = transfer.sendPack(transfer.newId(), PackUpload.of(pack), "pvp.x", "parent", properties, null)
            assertEquals("one request for 40 files", 1, drive.count("multipart") + drive.count("start"))
            val sealed = VaultPack.fromProperties(entry.appProperties)!!
            val directory = VaultPack.open(master, sealed)

            /** Every picture in one read. */
            val heads = api.readRange(entry.id, directory.headsStart, directory.contentsStart - 1)
            assertEquals(1, drive.count("media"))
            smalls.forEachIndexed { i, s ->
                val at = (directory.headStart(i) - directory.headsStart).toInt()
                val head = heads.copyOfRange(at, at + directory.members[i].headLength)
                val out = ByteArrayOutputStream()
                out.write(head)
                api.download(entry.id, out, directory.contentStart(i), directory.contentStart(i) + directory.contentLength(i))
                assertArrayEquals(s.plain, decrypt(out.toByteArray()))
            }

            /** A deletion marks the member in the pack's properties. */
            val marked = api.setProperties(entry.id, mapOf(VaultPack.DELETED_PROPERTY to VaultPack.deletedProperty(setOf(3, 5))))
            assertEquals(setOf(3, 5), VaultPack.deletedOf(marked.appProperties))
            assertEquals(setOf(3, 5), VaultPack.deletedOf(api.get(entry.id).appProperties))
            assertArrayEquals("the directory stays", sealed, VaultPack.fromProperties(api.get(entry.id).appProperties))
            api.trash(entry.id)
            assertNull(api.existing(entry.id))
        }
    }

    /**
     * 160 small files against a Drive that refuses past "3 new files a
     * second" (ten times faster here, as in [DriveUploadTest]): one file
     * each (0.1.6) takes the pace's 20 a second; in packs (0.1.7) two writes
     * carry them all. Neither is ever refused.
     */
    @Test
    fun `small files go up many times faster in packs`() = runBlocking(Dispatchers.IO) {
        val tenfold = FakeDrive.Limits(writesPerWindow = 15, writeWindowMs = 500)
        fun pace() = DriveLimits(writesPerSecond = 20.0, writesBurst = 4.0)
        val pause: suspend (Long) -> Unit = { delay(it / 10) }
        val smalls = List(160) { small("s$it.jpg", 32 * 1024, 1_000 + it, thumb = Random(it).nextBytes(4_000)) }

        val singles = FakeDrive(latencyMs = 25, limits = tenfold).use { drive ->
            val limits = pace()
            val transfer = VaultTransfer(api(drive, limits, pause), NoMemory)
            val started = System.nanoTime()
            coroutineScope {
                val places = Semaphore(8)
                smalls.mapIndexed { i, s ->
                    async { places.withPermit { transfer.send("s$i", s.plan, s.file, "enc$i", "parent", mapOf("pv" to "v"), 1_000L) } }
                }.awaitAll()
            }
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals(0, drive.refusedAll())
            assertEquals(160, drive.files.size)
            println("one file each (0.1.6): ${ms} ms, ${drive.files.size} Drive files, writes ${drive.count("multipart")}")
            ms
        }

        FakeDrive(latencyMs = 25, limits = tenfold).use { drive ->
            val limits = pace()
            val api = api(drive, limits, pause)
            val transfer = VaultTransfer(api, NoMemory)
            val started = System.nanoTime()
            val entries = coroutineScope {
                var rest = smalls
                val packs = ArrayList<PackPlan>()
                while (rest.isNotEmpty()) {
                    val pack = PackPlan.build(master, rest.map { it.plan to it.file })
                    packs += pack
                    rest = rest.drop(pack.plans.size)
                }
                val places = Semaphore(4)
                packs.map { pack ->
                    async {
                        places.withPermit {
                            transfer.sendPack(transfer.newId(), PackUpload.of(pack), "pvp.p", "parent", mapOf("pv" to "v", "pk" to "p") + VaultPack.toProperties(pack.sealedDirectory), null)
                        }
                    }
                }.awaitAll()
            }
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals(0, drive.refusedAll())
            assertEquals(0, limits.throttles.get())
            /** All 160 come back from the packs. */
            var found = 0
            entries.forEach { entry: DriveEntry ->
                val directory = VaultPack.open(master, VaultPack.fromProperties(entry.appProperties)!!)
                val bytes = drive.files.getValue(entry.id).content
                directory.members.forEachIndexed { i, m ->
                    val s = smalls.single { it.name == m.name }
                    val member = bytes.copyOfRange(directory.headStart(i).toInt(), directory.headStart(i).toInt() + m.headLength) +
                        bytes.copyOfRange(directory.contentStart(i).toInt(), (directory.contentStart(i) + directory.contentLength(i)).toInt())
                    assertArrayEquals(s.plain, decrypt(member))
                    found++
                }
            }
            assertEquals(160, found)
            println("in packs (0.1.7): ${ms} ms, ${drive.files.size} Drive files, writes ${drive.count("multipart") + drive.count("start")}; ${singles / ms.coerceAtLeast(1)}x faster")
            assertTrue("packs ${ms} ms vs singles ${singles} ms", ms * 5 < singles)
        }
    }
}
