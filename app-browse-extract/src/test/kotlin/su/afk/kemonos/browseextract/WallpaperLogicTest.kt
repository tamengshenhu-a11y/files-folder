package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.browseextract.wallpaper.CropMath
import su.afk.kemonos.browseextract.wallpaper.CropRect
import su.afk.kemonos.browseextract.wallpaper.NextPicture
import su.afk.kemonos.browseextract.wallpaper.ScheduleTimes
import su.afk.kemonos.browseextract.wallpaper.WpInterval
import su.afk.kemonos.browseextract.wallpaper.IntervalUnit
import su.afk.kemonos.browseextract.wallpaper.WpSchedule
import su.afk.kemonos.browseextract.wallpaper.WpSource
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.random.Random

class WallpaperLogicTest {

    private val pics = listOf("a", "b", "c")

    @Test
    fun `in order it wraps round, and starts over when the current one is gone`() {
        assertEquals("b", NextPicture.after(pics, "a", random = false))
        assertEquals("a", NextPicture.after(pics, "c", random = false))
        assertEquals("a", NextPicture.after(pics, "removed", random = false))
        assertEquals("a", NextPicture.after(pics, null, random = false))
        assertNull(NextPicture.after(emptyList(), "a", random = false))
        assertEquals("only", NextPicture.after(listOf("only"), "only", random = true))
    }

    @Test
    fun `random never repeats the current picture`() {
        val rng = Random(42)
        repeat(500) {
            val next = NextPicture.after(pics, "b", random = true, rng = rng)
            assertNotEquals("b", next)
        }
        val seen = (1..300).map { NextPicture.after(pics, "b", random = true, rng = rng) }.toSet()
        assertEquals(setOf("a", "c"), seen)
    }

    @Test
    fun `next source cycles through albums then folders`() {
        val sources = listOf(WpSource.Album("1"), WpSource.Album("2"), WpSource.Folder("/f"))
        assertEquals(WpSource.Album("2"), NextPicture.sourceAfter(sources, WpSource.Album("1")))
        assertEquals(WpSource.Album("1"), NextPicture.sourceAfter(sources, WpSource.Folder("/f")))
        assertEquals(WpSource.Album("1"), NextPicture.sourceAfter(sources, null))
    }

    private fun at(text: String) = LocalDateTime.parse(text)

    @Test
    fun `weekly schedule fires on the next chosen day`() {
        /** 2026-11-30 is a Monday. */
        val weekdays = WpSchedule(id = "w", hour = 8, minute = 0, days = setOf(1, 2, 3, 4, 5))
        assertEquals(at("2026-11-30T08:00"), ScheduleTimes.next(weekdays, at("2026-11-30T07:59")))
        assertEquals(at("2026-12-01T08:00"), ScheduleTimes.next(weekdays, at("2026-11-30T08:00")))
        /** Friday after 8 jumps over the weekend. */
        assertEquals(at("2026-12-07T08:00"), ScheduleTimes.next(weekdays, at("2026-12-04T09:00")))
        assertNull(ScheduleTimes.next(weekdays.copy(active = false), at("2026-11-30T07:00")))
        assertNull(ScheduleTimes.next(weekdays.copy(days = emptySet()), at("2026-11-30T07:00")))
    }

    @Test
    fun `an end date stops a weekly schedule`() {
        val until = WpSchedule(id = "u", hour = 8, minute = 0, until = LocalDate.parse("2026-12-01").toEpochDay())
        assertEquals(at("2026-12-01T08:00"), ScheduleTimes.next(until, at("2026-11-30T09:00")))
        assertNull(ScheduleTimes.next(until, at("2026-12-01T09:00")))
    }

    @Test
    fun `a date fires once, or every year`() {
        val day = LocalDate.parse("2026-12-24").toEpochDay()
        val once = WpSchedule(id = "d", hour = 20, minute = 30, date = day)
        assertEquals(at("2026-12-24T20:30"), ScheduleTimes.next(once, at("2026-12-01T00:00")))
        assertNull(ScheduleTimes.next(once, at("2026-12-24T21:00")))
        val yearly = once.copy(yearly = true)
        assertEquals(at("2027-12-24T20:30"), ScheduleTimes.next(yearly, at("2026-12-24T21:00")))
        val leap = WpSchedule(id = "l", hour = 0, minute = 0, date = LocalDate.parse("2028-02-29").toEpochDay(), yearly = true)
        assertEquals(at("2029-02-28T00:00"), ScheduleTimes.next(leap, at("2028-03-01T00:00")))
    }

    @Test
    fun `schedules read in plain words`() {
        assertEquals("毎日", ScheduleTimes.describe(WpSchedule(id = "a", hour = 8, minute = 0)))
        assertEquals("平日", ScheduleTimes.describe(WpSchedule(id = "a", hour = 8, minute = 0, days = setOf(1, 2, 3, 4, 5))))
        assertEquals("月・水・金", ScheduleTimes.describe(WpSchedule(id = "a", hour = 8, minute = 0, days = setOf(5, 1, 3))))
    }

    @Test
    fun `interval never drops below ten seconds`() {
        assertEquals(10_000, WpInterval(true, 1, IntervalUnit.SECONDS).millis)
        assertEquals(15 * 60_000L, WpInterval(true, 15, IntervalUnit.MINUTES).millis)
    }

    private fun close(a: CropRect, b: CropRect) =
        abs(a.left - b.left) < 1e-4 && abs(a.top - b.top) < 1e-4 && abs(a.right - b.right) < 1e-4 && abs(a.bottom - b.bottom) < 1e-4

    @Test
    fun `the default crop is the largest centred one of the screen's shape`() {
        /** A 2000x1000 landscape picture on a 1:2 portrait screen: a centred strip a quarter as wide. */
        assertTrue(close(CropRect(0.375f, 0f, 0.625f, 1f), CropMath.centred(2000, 1000, 0.5f)))
        /** A tall 1000x4000 picture on the same screen: full width, half the height in the middle. */
        assertTrue(close(CropRect(0f, 0.25f, 1f, 0.75f), CropMath.centred(1000, 4000, 0.5f)))
    }

    @Test
    fun `moving and pinching keeps the crop inside the picture and its shape`() {
        val start = CropMath.centred(2000, 1000, 0.5f)
        val pushed = CropMath.moveAndScale(start, dx = 5f, dy = 0f, scale = 1f, imageWidth = 2000, imageHeight = 1000)
        assertEquals(1f, pushed.right, 1e-4f)
        val smaller = CropMath.moveAndScale(start, 0f, 0f, 0.5f, 2000, 1000)
        assertEquals(start.width / 2, smaller.width, 1e-4f)
        assertEquals(smaller.width * 2000 / (smaller.height * 1000), 0.5f, 1e-3f)
        val tooBig = CropMath.moveAndScale(smaller, 0f, 0f, 10f, 2000, 1000)
        assertEquals(start.height, tooBig.height, 1e-4f)
        val tiny = CropMath.moveAndScale(start, 0f, 0f, 0.01f, 2000, 1000)
        assertEquals(start.width * 0.1f, tiny.width, 1e-4f)
    }
}
