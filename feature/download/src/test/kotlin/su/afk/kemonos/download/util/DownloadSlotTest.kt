package su.afk.kemonos.download.util

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSlotTest {

    private val now = 10_000_000L

    private fun row(id: Long, status: Int, reason: Int = 0, ageMs: Long = 0L) =
        LoaderRow(id = id, status = status, reason = reason, lastModifiedMs = now - ageMs)

    @Test
    fun runningAndJustQueuedDownloadsTakeASlot() {
        val usage = slotUsage(
            listOf(
                row(1, DownloadManager.STATUS_RUNNING),
                row(2, DownloadManager.STATUS_PENDING, ageMs = 500),
            ),
            now,
        )
        assertEquals(1, usage.running)
        assertEquals(2, usage.occupying)
        assertEquals(2, usage.outstanding)
    }

    /** On the emulator the downloader held back 17 and, once let go, started six and more within a second. */
    @Test
    fun aDownloadTheDownloaderHoldsBackStopsNewOnes() {
        val held = slotUsage(listOf(row(1, DownloadManager.STATUS_PENDING, ageMs = 5 * 60_000L)), now)
        assertEquals(1, held.occupying)
        assertEquals(1, held.deferred)
        assertFalse(hasDownloadRoom(held.occupying, held.outstanding, cap = 5, maxOutstanding = 25, deferred = held.deferred))

        val justQueued = slotUsage(listOf(row(2, DownloadManager.STATUS_PENDING, ageMs = 1_000L)), now)
        assertEquals(0, justQueued.deferred)
        assertTrue(hasDownloadRoom(justQueued.occupying, justQueued.outstanding, cap = 5, maxOutstanding = 25, deferred = justQueued.deferred))
    }

    /** Once the queue stuck for good behind ones the downloader never started. */
    @Test
    fun aDownloadAbandonedForHalfAnHourFreesItsSlot() {
        val usage = slotUsage(listOf(row(1, DownloadManager.STATUS_PENDING, ageMs = 40 * 60_000L)), now)
        assertEquals(0, usage.occupying)
        assertEquals(0, usage.deferred)
        assertEquals(1, usage.outstanding)
    }

    /** The downloader resumes these on its own and all at once: on the emulator 15 came back 8 at a time. */
    @Test
    fun pausedDownloadsKeepTheirSlot() {
        val usage = slotUsage(
            listOf(
                row(1, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_TO_RETRY, ageMs = 40 * 60_000L),
                row(2, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_FOR_NETWORK, ageMs = 40 * 60_000L),
                row(3, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_QUEUED_FOR_WIFI, ageMs = 40 * 60_000L),
                row(4, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_UNKNOWN, ageMs = 60_000L),
            ),
            now,
        )
        assertEquals(4, usage.occupying)
    }

    @Test
    fun aLongForgottenPauseForNoKnownReasonFreesItsSlot() {
        val usage = slotUsage(
            listOf(row(1, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_UNKNOWN, ageMs = 40 * 60_000L)),
            now,
        )
        assertEquals(0, usage.occupying)
        assertEquals(1, usage.outstanding)
    }

    @Test
    fun finishedOrFailedDownloadsFreeTheirSlot() {
        val usage = slotUsage(
            listOf(row(1, DownloadManager.STATUS_FAILED, 404), row(2, DownloadManager.STATUS_SUCCESSFUL)),
            now,
        )
        assertEquals(0, usage.occupying)
        assertEquals(0, usage.outstanding)
    }

    @Test
    fun roomIsLeftOnlyBelowTheCap() {
        val cap = 5
        assertFalse(hasDownloadRoom(occupying = cap, outstanding = cap, cap = cap, maxOutstanding = 25))
        assertTrue(hasDownloadRoom(occupying = cap - 1, outstanding = cap - 1, cap = cap, maxOutstanding = 25))
        assertFalse(hasDownloadRoom(occupying = 0, outstanding = 25, cap = cap, maxOutstanding = 25))
    }

    /** One old 429 in the list used to cost every later file half a minute. */
    @Test
    fun onlyRecentAnswersAskToSlowDown() {
        val stale = slowDownSignals(listOf(row(1, DownloadManager.STATUS_FAILED, 429, ageMs = 60 * 60_000L)), emptySet(), now)
        assertFalse(stale.slowDown)

        val fresh = slowDownSignals(listOf(row(2, DownloadManager.STATUS_FAILED, 429, ageMs = 1_000L)), emptySet(), now)
        assertTrue(fresh.slowDown)
        assertEquals(setOf(2L), fresh.consumed)

        val again = slowDownSignals(listOf(row(2, DownloadManager.STATUS_FAILED, 429, ageMs = 2_000L)), setOf(2L), now)
        assertFalse("each answer asks once", again.slowDown)
    }

    @Test
    fun busyServerAndWaitingToRetryAskToSlowDown() {
        assertTrue(slowDownSignals(listOf(row(1, DownloadManager.STATUS_FAILED, 503, ageMs = 1_000L)), emptySet(), now).slowDown)
        assertTrue(
            slowDownSignals(
                listOf(row(2, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_TO_RETRY, ageMs = 1_000L)),
                emptySet(),
                now,
            ).slowDown
        )
        assertFalse(
            "waiting for Wi-Fi is not the server's doing",
            slowDownSignals(
                listOf(row(3, DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_QUEUED_FOR_WIFI, ageMs = 1_000L)),
                emptySet(),
                now,
            ).slowDown,
        )
    }

    @Test
    fun aSingleForbiddenFileIsNotARequestToSlowDownButARunIs() {
        val one = slowDownSignals(listOf(row(1, DownloadManager.STATUS_FAILED, 403, ageMs = 1_000L)), emptySet(), now)
        assertFalse(one.slowDown)
        assertTrue(one.consumed.isEmpty())

        val run = slowDownSignals(
            (1L..3L).map { row(it, DownloadManager.STATUS_FAILED, 403, ageMs = 1_000L * it) },
            emptySet(),
            now,
        )
        assertTrue(run.slowDown)
        assertEquals(setOf(1L, 2L, 3L), run.consumed)
    }

    @Test
    fun pausesDoubleUpToFiveMinutesAndCalmDown() {
        val cooldown = ServerCooldown(baseMs = 30_000L, maxMs = 300_000L, calmMs = 600_000L)
        var t = 0L
        val pauses = (1..6).map {
            t += 20_000L
            cooldown.asked(t, answeredAtMs = t)
            cooldown.untilMs - t
        }
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L), pauses)

        t += 700_000L
        cooldown.asked(t, answeredAtMs = t)
        assertEquals("ten quiet minutes start over", 30_000L, cooldown.untilMs - t)
    }

    /** Two files that got 503 almost together stretched the pause to two minutes instead of one. */
    @Test
    fun answersToRequestsAlreadyUnderWayAreTheSameEpisode() {
        val cooldown = ServerCooldown(baseMs = 30_000L, maxMs = 300_000L, calmMs = 600_000L, sameEpisodeMs = 10_000L)
        assertTrue(cooldown.asked(nowMs = 100_000L, answeredAtMs = 99_000L))
        assertEquals(130_000L, cooldown.untilMs)

        /** Seen only after the pause, but answered a second after the first. */
        assertFalse(cooldown.asked(nowMs = 131_000L, answeredAtMs = 101_000L))
        assertEquals(130_000L, cooldown.untilMs)

        /** Answered again after we had slowed down: the server still asks. */
        assertTrue(cooldown.asked(nowMs = 140_000L, answeredAtMs = 139_000L))
        assertEquals(200_000L, cooldown.untilMs)
    }
}
