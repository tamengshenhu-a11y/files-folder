package su.afk.kemonos.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.drive.BudgetStore
import su.afk.kemonos.vault.drive.DriveCall
import su.afk.kemonos.vault.drive.DriveLimitReached
import su.afk.kemonos.vault.drive.DriveLimits
import su.afk.kemonos.vault.drive.DriveRefusal
import su.afk.kemonos.vault.drive.DriveRoom
import su.afk.kemonos.vault.drive.DriveShape
import su.afk.kemonos.vault.drive.LimitClock
import su.afk.kemonos.vault.drive.LimitKind
import su.afk.kemonos.vault.drive.StorageRoom
import su.afk.kemonos.vault.drive.UploadBudget
import java.io.IOException
import java.time.Instant

/** A clock that moves only when someone waits on it. */
class FakeClock(var time: Long = Instant.parse("2026-12-03T00:00:00Z").toEpochMilli()) : LimitClock {
    override fun now() = time
    override suspend fun sleep(ms: Long) {
        time += ms
    }
}

/**
 * The paces of [DriveLimits] against Drive's published limits, in the
 * limiter's own time: every window of every length is checked, not an
 * average.
 */
class DriveLimitsTest {

    /** The most events of [times] in any window of [windowMs]. */
    private fun mostIn(times: List<Long>, windowMs: Long): Int {
        var most = 0
        var start = 0
        for (end in times.indices) {
            while (times[end] - times[start] >= windowMs) start++
            most = maxOf(most, end - start + 1)
        }
        return most
    }

    private fun mostUnitsIn(times: List<Long>, cost: Int, windowMs: Long) = mostIn(times, windowMs) * cost

    @Test
    fun `new files never go over 3 a second sustained`() = runBlocking {
        val clock = FakeClock()
        val limits = DriveLimits(clock)
        val times = List(300) {
            limits.acquire(DriveCall.WRITE)
            clock.time
        }
        /** Google: avoid more than 3 writes a second, sustained. Here never over any 4 seconds or longer. */
        for (seconds in 4..120) {
            val most = mostIn(times, seconds * 1_000L)
            assertTrue("$most writes in $seconds s", most <= 3 * seconds)
        }
        /** And the pace is 2 a second: 300 files in about 148 seconds, not slower. */
        val took = times.last() - times.first()
        assertTrue("took $took ms", took in 147_000..149_000)
        println("300 new files: ${took / 1000} s, most in 1 s: ${mostIn(times, 1_000)}, in 10 s: ${mostIn(times, 10_000)}, in 60 s: ${mostIn(times, 60_000)}")
    }

    @Test
    fun `quota units never go over 40 percent of a minute`() = runBlocking {
        val clock = FakeClock()
        val limits = DriveLimits(clock)
        /** The heaviest request (content, 200 units), as fast as the app could ask. */
        val times = List(3_000) {
            limits.acquire(DriveCall.DOWNLOAD)
            clock.time
        }
        val most = mostUnitsIn(times, 200, 60_000)
        assertTrue("$most units in a minute", most <= 130_000)
        assertTrue("$most units in a minute is under 325,000 even twice", most * 2 < 325_000)
        /** Requests: Google's older 20,000 per 100 seconds. */
        val cheap = FakeClock()
        val reads = DriveLimits(cheap)
        val readTimes = List(20_000) {
            reads.acquire(DriveCall.READ)
            cheap.time
        }
        val calls = mostIn(readTimes, 100_000)
        assertTrue("$calls calls in 100 s", calls <= 8_200)
        println("content reads: most $most units a minute (325,000 allowed); cheap reads: most $calls calls in 100 s (20,000)")
    }

    @Test
    fun `a read does not wait behind writes`() = runBlocking(Dispatchers.Default) {
        val limits = DriveLimits(writesPerSecond = 2.0, writesBurst = 1.0)
        val writes = launch { repeat(6) { limits.acquire(DriveCall.WRITE) } }
        delay(20)
        val started = System.nanoTime()
        limits.acquire(DriveCall.READ)
        val waited = (System.nanoTime() - started) / 1_000_000
        assertTrue("the read waited $waited ms", waited < 100)
        writes.cancel()
    }

    @Test
    fun `after too fast everything pauses and the pace halves, then comes back`() = runBlocking {
        val clock = FakeClock()
        val limits = DriveLimits(clock)
        limits.throttled(3_000)
        limits.throttled(2_000)
        assertEquals("two answers at once halve it once", 0.5, limits.speed(), 1e-9)
        val before = clock.time
        limits.acquire(DriveCall.READ)
        assertTrue("waited ${clock.time - before}", clock.time - before >= 3_000)

        /** Half the pace: 4 saved up, then 1 a second. */
        val start = clock.time
        repeat(14) { limits.acquire(DriveCall.WRITE) }
        assertTrue("half pace: ${clock.time - start}", clock.time - start >= 9_000)

        /** A quarter more each quiet minute, never over the full pace. */
        clock.time += 61_000
        limits.acquire(DriveCall.READ)
        assertEquals(0.625, limits.speed(), 1e-9)
        repeat(10) {
            clock.time += 61_000
            limits.acquire(DriveCall.READ)
        }
        assertEquals(1.0, limits.speed(), 1e-9)
    }

    @Test
    fun `pauses follow Google's formula`() {
        assertEquals(1_000, DriveLimits.backoff(0, 0))
        assertEquals(2_400, DriveLimits.backoff(1, 400))
        assertEquals(17_000, DriveLimits.backoff(4, 1_000))
        assertEquals(DriveLimits.MAX_BACKOFF_MS, DriveLimits.backoff(6, 1_000))
        assertEquals(DriveLimits.MAX_BACKOFF_MS, DriveLimits.backoff(30, 0))
    }

    @Test
    fun `downloads stop before the day's bytes and go on after midnight Pacific`() {
        /** 12:00 in Los Angeles (PST, UTC-8). */
        val clock = FakeClock(Instant.parse("2026-12-03T20:00:00Z").toEpochMilli())
        val limits = DriveLimits(clock, downloadPerDay = 1_000)
        limits.checkDownload()
        limits.downloaded(1_000)
        val until = try {
            limits.checkDownload()
            fail("over the day's bytes")
            0L
        } catch (limit: DriveLimitReached) {
            assertEquals(LimitKind.DAILY_DOWNLOAD, limit.kind)
            limit.until
        }
        assertEquals(Instant.parse("2026-12-04T08:00:00Z").toEpochMilli(), until)
        clock.time = until
        limits.checkDownload()
        /** Summer time: midnight is 07:00 UTC. */
        assertEquals(
            Instant.parse("2026-07-02T07:00:00Z").toEpochMilli(),
            DriveLimits.nextPacificMidnight(Instant.parse("2026-07-01T12:00:00Z").toEpochMilli()),
        )
    }

    private class MemoryStore : BudgetStore {
        var hours: Map<Long, Long> = emptyMap()
        override fun load() = hours
        override fun save(hours: Map<Long, Long>) {
            this.hours = HashMap(hours)
        }
    }

    @Test
    fun `the day's uploads stop under the cap and go on a day after`() {
        val clock = FakeClock()
        val store = MemoryStore()
        val budget = UploadBudget(store, cap = 1_000, now = clock::now)
        budget.reserve(600)
        clock.time += 3 * UploadBudget.HOUR + 1
        budget.reserve(300)
        val until = try {
            budget.reserve(200)
            fail("over the cap")
            0L
        } catch (limit: DriveLimitReached) {
            assertEquals(LimitKind.DAILY_UPLOAD, limit.kind)
            limit.until
        }
        /** The first 600 count for a whole day after their hour; then 200 more fit. */
        val firstHour = (clock.time - 3 * UploadBudget.HOUR - 1) / UploadBudget.HOUR
        assertEquals((firstHour + 25) * UploadBudget.HOUR, until)
        assertTrue(until - (clock.time - 3 * UploadBudget.HOUR - 1) >= 24 * UploadBudget.HOUR)

        /** Kept across a restart of the app. */
        assertEquals(900, UploadBudget(store, cap = 1_000, now = clock::now).used())

        /** A failed file gives back what was not sent. */
        budget.refund(300)
        budget.reserve(200)
        assertEquals(800, budget.used())

        clock.time = until
        assertEquals("the first hour is gone", 200, budget.used())
        try {
            budget.reserve(1_001)
            fail("larger than a day")
        } catch (_: DriveRefusal) {
        }
    }

    @Test
    fun `the storage keeps room to spare`() = runBlocking {
        val clock = FakeClock()
        var usage = 9_000L
        var reads = 0
        val room = StorageRoom({ reads++; DriveRoom(limit = 10_000, usage = usage, maxUploadSize = 5_000) }, clock::now, minMargin = 500)
        room.reserve(400)
        room.done(400)
        /** 9,000 used + 400 sent since + 500 spare: 100 more fit, not 101. */
        room.reserve(100)
        try {
            room.reserve(1)
            fail("into the spare room")
        } catch (limit: DriveLimitReached) {
            assertEquals(LimitKind.STORAGE, limit.kind)
        }
        room.release(100)
        assertEquals("asked once", 1, reads)
        /** Read again after a while: the person made room. */
        usage = 1_000
        clock.time += StorageRoom.REFRESH_MS + 1
        room.reserve(4_000)
        assertEquals(2, reads)
        try {
            room.reserve(5_001)
            fail("larger than Drive takes")
        } catch (_: DriveRefusal) {
        }
        /** No answer from Drive: no guard rather than no upload. */
        val blind = StorageRoom({ throw IOException("offline") }, clock::now)
        blind.reserve(1L shl 40)
        /** No limit (a plan without one). */
        StorageRoom({ DriveRoom(null, Long.MAX_VALUE / 2, null) }, clock::now).reserve(1L shl 40)
    }

    @Test
    fun `paths never go deeper than Drive allows`() {
        val shallow = listOf("a", "b", "c.jpg")
        assertEquals(shallow, DriveShape.fitDepth(shallow))
        val deep = List(150) { "d$it" } + "x.jpg"
        val fitted = DriveShape.fitDepth(deep)
        assertEquals(DriveShape.MAX_FOLDERS + 1, fitted.size)
        assertEquals("x.jpg", fitted.last())
        assertTrue("nothing lost", fitted[DriveShape.MAX_FOLDERS - 1].startsWith("d${DriveShape.MAX_FOLDERS - 1} › ") && fitted[DriveShape.MAX_FOLDERS - 1].endsWith("d149"))
        /** With the vault folder itself: under 100 levels. */
        assertTrue(1 + DriveShape.MAX_FOLDERS < 100)
        assertEquals(fitted, DriveShape.fitDepth(fitted))
    }

    @Test
    fun `many at once share the pace`() = runBlocking(Dispatchers.Default) {
        /** 20 coroutines asking at the same time get the same pace as one (a tenth of the time scale). */
        val limits = DriveLimits(writesPerSecond = 20.0, writesBurst = 4.0)
        val started = System.nanoTime()
        val times = List(20) {
            async {
                List(3) {
                    limits.acquire(DriveCall.WRITE)
                    (System.nanoTime() - started) / 1_000_000
                }
            }
        }.awaitAll().flatten().sorted()
        val most = mostIn(times, 500)
        assertTrue("$most in half a second", most <= 4 + 10 + 1)
        assertTrue("60 at 20 a second: ${times.last()} ms", times.last() in 2_500..3_600)
    }
}
