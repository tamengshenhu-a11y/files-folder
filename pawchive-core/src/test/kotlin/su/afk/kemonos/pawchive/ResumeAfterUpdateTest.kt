package su.afk.kemonos.pawchive

import android.app.DownloadManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import su.afk.kemonos.pawchive.archive.DownloaderRow
import su.afk.kemonos.pawchive.archive.PawUnpackJournal
import su.afk.kemonos.pawchive.archive.pickUnfinished
import su.afk.kemonos.pawchive.download.AfterUpdate
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.RetryBudget
import su.afk.kemonos.pawchive.download.afterUpdate
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import java.io.File

/** A queue cut off by an app update picks up where it was. */
class ResumeAfterUpdateTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun tracked(id: Long, url: String, createdAt: Long = id) = TrackedDownload(
        downloadId = id,
        url = url,
        fileName = "f$id.png",
        service = "fanbox",
        creatorName = "c",
        postId = "1",
        postTitle = "t",
        createdAtMs = createdAt,
    )

    private fun row(status: Int, waitingToMove: Boolean = false) = DownloaderRow(status, waitingToMove)

    private val a = "https://file.example/data/aa/bb/aaaa.png?f=a.png"
    private val b = "https://file.example/data/cc/dd/bbbb.png?f=b.png"
    private val c = "https://file.example/data/ee/ff/cccc.png?f=c.png"

    @Test
    fun filesStillAtTheDownloaderAreCarriedOver() {
        val picked = pickUnfinished(
            urls = listOf(a, b, c),
            tracked = listOf(tracked(1, a), tracked(2, b), tracked(3, c)),
            rows = mapOf(
                1L to row(DownloadManager.STATUS_RUNNING),
                2L to row(DownloadManager.STATUS_PENDING),
                3L to row(DownloadManager.STATUS_PAUSED),
            ),
        )
        assertEquals(mapOf(a.substringBefore('?') to 1L, b.substringBefore('?') to 2L, c.substringBefore('?') to 3L), picked)
    }

    @Test
    fun aFinishedFileIsCarriedOverOnlyWhileItWaitsToBeMoved() {
        val picked = pickUnfinished(
            urls = listOf(a, b),
            tracked = listOf(tracked(1, a), tracked(2, b)),
            rows = mapOf(
                1L to row(DownloadManager.STATUS_SUCCESSFUL, waitingToMove = true),
                2L to row(DownloadManager.STATUS_SUCCESSFUL, waitingToMove = false),
            ),
        )
        assertEquals(mapOf(a.substringBefore('?') to 1L), picked)
    }

    @Test
    fun failedOrForgottenDownloadsAreNotWaitedFor() {
        val picked = pickUnfinished(
            urls = listOf(a, b),
            tracked = listOf(tracked(1, a), tracked(2, b)),
            rows = mapOf(1L to row(DownloadManager.STATUS_FAILED)),
        )
        assertTrue(picked.isEmpty())
    }

    @Test
    fun onlyThisQueuesLinksCountAndTheQueryDoesNot() {
        val otherQuery = a.substringBefore('?') + "?f=renamed.png"
        val picked = pickUnfinished(
            urls = listOf(otherQuery),
            tracked = listOf(tracked(1, a), tracked(2, b)),
            rows = mapOf(
                1L to row(DownloadManager.STATUS_RUNNING),
                2L to row(DownloadManager.STATUS_RUNNING),
            ),
        )
        assertEquals(mapOf(a.substringBefore('?') to 1L), picked)
    }

    @Test
    fun theLatestRecordOfALinkDecides() {
        /** Restarted from the list: the old record failed, the new one runs. */
        val restarted = pickUnfinished(
            urls = listOf(a),
            tracked = listOf(tracked(1, a, createdAt = 100), tracked(7, a, createdAt = 200)),
            rows = mapOf(
                1L to row(DownloadManager.STATUS_FAILED),
                7L to row(DownloadManager.STATUS_RUNNING),
            ),
        )
        assertEquals(mapOf(a.substringBefore('?') to 7L), restarted)

        /** The newer record failed: nothing to wait for, even if an older one is still listed. */
        val failedAgain = pickUnfinished(
            urls = listOf(a),
            tracked = listOf(tracked(1, a, createdAt = 100), tracked(7, a, createdAt = 200)),
            rows = mapOf(
                1L to row(DownloadManager.STATUS_RUNNING),
                7L to row(DownloadManager.STATUS_FAILED),
            ),
        )
        assertTrue(failedAgain.isEmpty())
    }

    @Test
    fun theUnpackJournalOutlivesTheProcess() {
        val file = File(temp.root, "paw-unpack-pending.txt")
        val archive = File(temp.root, "Pawchiv/c/1/0000_20261101_t\tab_01.zip")

        val before = PawUnpackJournal(file)
        before.add(41, archive)
        before.add(42, File(temp.root, "b.zip"))
        before.remove(42)

        /** A new process reads what the killed one left. */
        val after = PawUnpackJournal(file)
        assertEquals(mapOf(41L to archive.absolutePath), after.entries())
        assertTrue(after.contains(41))
        assertFalse(after.contains(42))

        after.remove(41)
        assertTrue(after.entries().isEmpty())
        assertFalse("an empty journal leaves no file", file.exists())
    }

    @Test
    fun brokenJournalLinesAreIgnored() {
        val file = File(temp.root, "paw-unpack-pending.txt")
        file.writeText("x\t/a.zip\n12\t\n\n13\t/storage/emulated/0/Pawchiv/c/1/b.zip\n")
        assertEquals(mapOf(13L to "/storage/emulated/0/Pawchiv/c/1/b.zip"), PawUnpackJournal(file).entries())
    }

    @Test
    fun aQueueTheUpdateCutOffStartsAgainAtOnce() {
        assertEquals(
            AfterUpdate.RESTART,
            afterUpdate(readable = true, runIsCurrent = true, unfinished = true, wasRunning = true, runningHere = false),
        )
    }

    @Test
    fun queuesThatWaitOrRunAgainAreLeftToWorkManager() {
        /** Waiting for the network or for its retry after an error: that pause is meant. */
        assertEquals(
            AfterUpdate.LEAVE,
            afterUpdate(readable = true, runIsCurrent = true, unfinished = true, wasRunning = false, runningHere = false),
        )
        /** WorkManager was quicker and runs it in this process already: not cut off a second time. */
        assertEquals(
            AfterUpdate.LEAVE,
            afterUpdate(readable = true, runIsCurrent = true, unfinished = true, wasRunning = true, runningHere = true),
        )
    }

    @Test
    fun endedStoppedOrUnreadableQueuesAreForgotten() {
        assertEquals(
            AfterUpdate.FORGET,
            afterUpdate(readable = true, runIsCurrent = true, unfinished = false, wasRunning = true, runningHere = false),
        )
        assertEquals(
            "stopped by the user before the update",
            AfterUpdate.FORGET,
            afterUpdate(readable = true, runIsCurrent = false, unfinished = true, wasRunning = true, runningHere = false),
        )
        assertEquals(
            AfterUpdate.FORGET,
            afterUpdate(readable = false, runIsCurrent = false, unfinished = true, wasRunning = true, runningHere = false),
        )
    }

    @Test
    fun aRequestSurvivesBeingWrittenDown() {
        val request = PawDownloadRequest(
            service = "fanbox",
            creatorId = "9400",
            creatorName = "ハムスタジオ",
            postId = null,
            kinds = setOf(PawFileKind.IMAGE, PawFileKind.ZIP),
            snapshotPath = null,
            runToken = 7,
            batchPath = "/data/user/0/x/cache/paw-post-handoff/fanbox-9400-batch-1a.json",
        )
        assertEquals(request, PawDownloadRequest.decode(request.encode()))
        assertEquals(null, PawDownloadRequest.decode("not json"))
        assertEquals(
            "no kinds, nothing to download",
            null,
            PawDownloadRequest.decode(request.copy(kinds = emptySet()).encode()),
        )
    }

    @Test
    fun onlyErrorsUseUpTheRetries() {
        val stored = HashMap<String, Int>()
        val budget = RetryBudget(
            read = { stored[it] ?: 0 },
            write = { name, value -> if (value == null) stored.remove(name) else stored[name] = value },
            maxRetries = 3,
        )

        /** Starts after an update or a killed process never call failed(): nothing is used up. */
        assertTrue(budget.failed("q"))
        assertTrue(budget.failed("q"))
        assertTrue(budget.failed("q"))
        assertFalse("the fourth error ends the queue", budget.failed("q"))
        assertTrue("and the next queue starts afresh", stored.isEmpty())

        assertTrue(budget.failed("other"))
        budget.reset("other")
        assertTrue(stored.isEmpty())
    }
}
