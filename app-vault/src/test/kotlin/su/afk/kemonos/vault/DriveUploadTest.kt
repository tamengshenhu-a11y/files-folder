package su.afk.kemonos.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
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
import su.afk.kemonos.vault.drive.BudgetStore
import su.afk.kemonos.vault.drive.DriveAuth
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.DriveLimitReached
import su.afk.kemonos.vault.drive.DriveLimits
import su.afk.kemonos.vault.drive.LimitKind
import su.afk.kemonos.vault.drive.StorageRoom
import su.afk.kemonos.vault.drive.UploadBudget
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
 * and lost answers end with exactly one whole file; and against a Drive that
 * refuses as the real one does past its limits, the app never gets a
 * refusal while the earlier way does.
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

    private fun api(drive: FakeDrive, limits: DriveLimits = DriveLimits(), pause: suspend (Long) -> Unit = {}) =
        VaultDriveApi(http, auth, base = drive.base, pause = pause, limits = limits)

    /**
     * Drive's limits at ten times the speed, so a test takes seconds: "3
     * writes a second sustained" is 15 in any half second here, and the
     * app's pace (2 a second, 4 saved up) is 20 a second with 4 saved up.
     * Pauses are a tenth too.
     */
    private val tenfold = FakeDrive.Limits(writesPerWindow = 15, writeWindowMs = 500)
    private fun tenfoldPace() = DriveLimits(writesPerSecond = 20.0, writesBurst = 4.0)
    private val tenfoldPause: suspend (Long) -> Unit = { delay(it / 10) }

    /** Up to 8 files at once, 4 of them large, as [su.afk.kemonos.vault.store.VaultUploader] sends. */
    private suspend fun sendAll(transfer: VaultTransfer, files: List<Pair<File, ByteArray>>, prefix: String) = kotlinx.coroutines.coroutineScope {
        val places = Semaphore(8)
        val bigPlaces = Semaphore(4)
        files.mapIndexed { i, (file, plain) ->
            async {
                runCatching {
                    places.withPermit {
                        if (plain.size >= VaultTransfer.SMALL_LIMIT) bigPlaces.withPermit { send(transfer, "$prefix$i", plan("f$i", plain.size), file) }
                        else send(transfer, "$prefix$i", plan("f$i", plain.size), file)
                    }
                }
            }
        }.awaitAll()
    }

    private class MemoryBudget : BudgetStore {
        var hours: Map<Long, Long> = emptyMap()
        override fun load() = hours
        override fun save(hours: Map<Long, Long>) {
            this.hours = HashMap(hours)
        }
    }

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
     * The same files, the same round trip to Drive (25 ms an answer), and no
     * limits on either side: the requests themselves. The old way (one file
     * at a time, a session even for a small file, 8 MB a request) against
     * the new one; printed, and the new one must be well ahead. With Drive's
     * limits the pace of new files decides instead (the next tests).
     */
    @Test
    fun `the transfer itself is much faster than the old one`() = runBlocking(Dispatchers.IO) {
        val small = List(48) { plainFile(64 * 1024, 100 + it) }
        val large = List(4) { plainFile(12 * 1024 * 1024, 200 + it) }
        val all = small + large

        val old = FakeDrive(latencyMs = 25).use { drive ->
            val transfer = VaultTransfer(api(drive, DriveLimits.unenforced()), Memory(), smallLimit = 0, chunk = 8L * 1024 * 1024, useIds = false)
            val started = System.nanoTime()
            all.forEachIndexed { i, (file, plain) -> send(transfer, "o$i", plan("f$i", plain.size), file) }
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals(all.size, drive.files.size)
            println("old way: ${ms} ms, ${drive.total()} requests ${drive.requests.mapValues { it.value.get() }}")
            ms
        }

        val new = FakeDrive(latencyMs = 25).use { drive ->
            val transfer = VaultTransfer(api(drive, DriveLimits.unenforced()), Memory())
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

    /**
     * 60 small files and 2 large ones, 8 at a time, against a Drive that
     * refuses past "3 writes a second" (ten times faster here): without a
     * pace (as 0.1.5 sent) Drive refuses; with the pace, never, and the files
     * go at the pace's full speed.
     */
    @Test
    fun `new files keep under Drive's write limit at full pace`() = runBlocking(Dispatchers.IO) {
        val files = List(60) { plainFile(64 * 1024, 300 + it) } + List(2) { plainFile(6 * 1024 * 1024, 400 + it) }

        val unpaced = FakeDrive(latencyMs = 25, limits = tenfold).use { drive ->
            val started = System.nanoTime()
            sendAll(VaultTransfer(api(drive, DriveLimits.unenforced(), tenfoldPause), Memory()), files, "u")
            val ms = (System.nanoTime() - started) / 1_000_000
            println("no pace (0.1.5): ${ms} ms, refused ${drive.refusals.mapValues { it.value.get() }}, files ${drive.files.size}/${files.size}, most writes in a window ${drive.peakWrites}")
            assertTrue("Drive refused the unpaced uploads", drive.refusedAll() > 0)
            ms
        }

        FakeDrive(latencyMs = 25, limits = tenfold).use { drive ->
            val limits = tenfoldPace()
            val started = System.nanoTime()
            val results = sendAll(VaultTransfer(api(drive, limits, tenfoldPause), Memory()), files, "p")
            val ms = (System.nanoTime() - started) / 1_000_000
            println("paced (0.1.6): ${ms} ms, refused ${drive.refusedAll()}, files ${drive.files.size}/${files.size}, most writes in a window ${drive.peakWrites} of 15")
            assertEquals("no refusal at all", 0, drive.refusedAll())
            assertEquals(0, limits.throttles.get())
            assertTrue(results.all { it.isSuccess })
            assertEquals(files.size, drive.files.size)
            drive.files.values.forEach { stored -> assertTrue(files.any { it.second.contentEquals(decrypt(stored.content)) }) }
            /** 62 new files, 4 at once and then 20 a second: 2.9 s at least; the pace is used to the full. */
            val floor = (files.size - 4) * 1000L / 20
            assertTrue("$ms ms against $floor ms", ms in floor..floor * 3 / 2)
            println("unpaced ${unpaced} ms vs paced ${ms} ms (the pace's floor: ${floor} ms)")
        }
    }

    /**
     * Content reads (picture heads, 200 quota units each) against a Drive
     * that allows 40,000 units a second here: unpaced they pass it, paced
     * (12,000 a second, 4,000 saved up: 40 %) never.
     */
    @Test
    fun `reads keep under Drive's quota units`() = runBlocking(Dispatchers.IO) {
        val units = FakeDrive.Limits(unitsPerWindow = 40_000, unitWindowMs = 1_000)
        suspend fun readMany(drive: FakeDrive, limits: DriveLimits): Long {
            val (file, plain) = plainFile(100_000, 7)
            val entry = send(VaultTransfer(api(drive, limits), Memory()), "r", plan("r.jpg", plain.size), file)
            val reader = api(drive, limits, tenfoldPause)
            val places = Semaphore(16)
            val started = System.nanoTime()
            List(220) { async { places.withPermit { runCatching { reader.readRange(entry.id, 0, 4_095) } } } }.awaitAll()
            return (System.nanoTime() - started) / 1_000_000
        }
        FakeDrive(latencyMs = 10, limits = units).use { drive ->
            val ms = readMany(drive, DriveLimits.unenforced())
            println("no pace: ${ms} ms, refused ${drive.refusals.mapValues { it.value.get() }}, most units in a second ${drive.peakUnits}")
            assertTrue(drive.refusedAll() > 0)
        }
        FakeDrive(latencyMs = 10, limits = units).use { drive ->
            val limits = DriveLimits(unitsPerSecond = 12_000.0, unitsBurst = 4_000.0)
            val ms = readMany(drive, limits)
            println("paced: ${ms} ms, refused ${drive.refusedAll()}, most units in a second ${drive.peakUnits} of 40,000")
            assertEquals(0, drive.refusedAll())
            assertTrue(drive.peakUnits <= 16_000 + 200)
            assertEquals(220, drive.count("media"))
        }
    }

    /** A Drive that takes 3,000,000 bytes a day: without the budget it refuses; with it the app stops first, then goes on a day later. */
    @Test
    fun `the day's upload limit is never reached`() = runBlocking(Dispatchers.IO) {
        val files = List(12) { plainFile(300_000, 500 + it) }
        FakeDrive(latencyMs = 0, limits = FakeDrive.Limits(dailyBytes = 3_000_000)).use { drive ->
            /** Drive's pauses in the limiter's own time: the refusals, not the waiting, are the point. */
            val transfer = VaultTransfer(api(drive, DriveLimits(FakeClock())), Memory())
            val results = files.mapIndexed { i, (file, plain) ->
                runCatching { send(transfer, "w$i", plan("w$i", plain.size), file) }
            }
            println("no budget: ${results.count { it.isSuccess }} sent, refused ${drive.refusals.mapValues { it.value.get() }}")
            assertTrue(drive.refused("dailyUpload") > 0)
        }
        FakeDrive(latencyMs = 0, limits = FakeDrive.Limits(dailyBytes = 3_000_000)).use { drive ->
            val clock = FakeClock()
            val budget = UploadBudget(MemoryBudget(), cap = 2_800_000, now = clock::now)
            val transfer = VaultTransfer(api(drive, DriveLimits(clock)), Memory(), budget = budget)
            var sent = 0
            var waitUntil = 0L
            for ((i, pair) in files.withIndex()) {
                try {
                    send(transfer, "b$i", plan("b$i", pair.second.size), pair.first)
                    sent++
                } catch (limit: DriveLimitReached) {
                    assertEquals(LimitKind.DAILY_UPLOAD, limit.kind)
                    waitUntil = limit.until
                    break
                }
            }
            println("budget: $sent sent, then wait ${(waitUntil - clock.time) / 3_600_000.0} h, refused ${drive.refusedAll()}")
            assertEquals(0, drive.refusedAll())
            assertEquals(9, sent)
            assertTrue(budget.used() <= 2_800_000)
            assertTrue(waitUntil - clock.time >= 24 * UploadBudget.HOUR)
        }
    }

    /** An account with 3,000,000 bytes of room: the app stops with room to spare instead of being told it is full. */
    @Test
    fun `a full account is never reached`() = runBlocking(Dispatchers.IO) {
        val files = List(12) { plainFile(300_000, 600 + it) }
        FakeDrive(latencyMs = 0, limits = FakeDrive.Limits(storageLimit = 3_000_000)).use { drive ->
            val transfer = VaultTransfer(api(drive, DriveLimits(FakeClock())), Memory())
            files.forEachIndexed { i, (file, plain) -> runCatching { send(transfer, "s$i", plan("s$i", plain.size), file) } }
            assertTrue(drive.refused("storageQuotaExceeded") > 0)
        }
        FakeDrive(latencyMs = 0, limits = FakeDrive.Limits(storageLimit = 3_000_000)).use { drive ->
            val api = api(drive, DriveLimits(FakeClock()))
            val transfer = VaultTransfer(api, Memory(), room = StorageRoom({ api.about() }, minMargin = 200_000))
            var sent = 0
            for ((i, pair) in files.withIndex()) {
                try {
                    send(transfer, "t$i", plan("t$i", pair.second.size), pair.first)
                    sent++
                } catch (limit: DriveLimitReached) {
                    assertEquals(LimitKind.STORAGE, limit.kind)
                    break
                }
            }
            val stored = drive.files.values.sumOf { it.content.size }
            println("room: $sent sent, $stored of 3,000,000 bytes used, refused ${drive.refusedAll()}, asked Drive ${drive.count("about")} times")
            assertEquals(0, drive.refusedAll())
            assertEquals(9, sent)
            assertTrue(stored + 200_000 <= 3_000_000)
        }
    }

    /** Drive says "too fast" twice: every request waits, the pace halves, and the file goes up once. */
    @Test
    fun `too fast pauses everything and slows down`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val clock = FakeClock()
            val limits = DriveLimits(clock)
            drive.tooFastNext.set(2)
            val (file, plain) = plainFile(80_000, 8)
            val start = clock.time
            val entry = send(VaultTransfer(api(drive, limits), Memory()), "z", plan("z.jpg", plain.size), file)
            assertEquals(2, limits.throttles.get())
            assertTrue("halved", limits.speed() < 1.0)
            assertTrue("paused as Google asks: ${clock.time - start} ms", clock.time - start >= 1_000 + 2_000)
            assertEquals(1, drive.files.size)
            assertArrayEquals(plain, decrypt(drive.files.getValue(entry.id).content))
        }
    }

    /** A 4xx in the middle of a resumable upload: Drive asks to start it again, and it ends as one whole file. */
    @Test
    fun `a 4xx during a resumable upload starts it again`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val (file, plain) = plainFile(1_500_000, 9)
            drive.failNextPut = 400
            val entry = send(VaultTransfer(api(drive), Memory(), smallLimit = 64 * 1024), "q", plan("q.mp4", plain.size), file)
            assertEquals(2, drive.count("start"))
            assertEquals(1, drive.files.size)
            assertArrayEquals(plain, decrypt(drive.files.getValue(entry.id).content))
        }
    }
}
