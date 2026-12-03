package su.afk.kemonos.pawchive

import android.app.DownloadManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.download.api.DownloadRow
import su.afk.kemonos.pawchive.download.Asked
import su.afk.kemonos.pawchive.download.FirstAnswer
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.PlannedDownload
import su.afk.kemonos.pawchive.download.PostTriage
import su.afk.kemonos.pawchive.download.PostWalk
import su.afk.kemonos.pawchive.download.firstAnswerOf
import su.afk.kemonos.pawchive.download.newestFirst
import su.afk.kemonos.pawchive.download.planDownloads
import su.afk.kemonos.pawchive.download.postsNewestFirst

/**
 * The queue's walk: newest first, posts whose files are gone left for the
 * end, and the end asking once more. A pretend source answers per file.
 */
class PostWalkTest {

    /**
     * A source where [goneUrls] are gone and [knownGone] are already written
     * down as gone (skipped without a request, like the worker does).
     */
    private class Source(private val goneUrls: Set<String>, private val knownGone: Set<String> = emptySet()) {
        /** Requests in the order the source saw them. */
        val requests = mutableListOf<String>()
        val settled = mutableListOf<String>()

        fun walk(predictAfter: Int = PostTriage.PREDICT_AFTER) = PostWalk(
            askFirst = { files ->
                var known = 0
                var answer: Asked? = null
                for ((index, file) in files.withIndex()) {
                    if (file.url in knownGone) {
                        known++
                        continue
                    }
                    requests += file.url
                    answer = Asked(if (file.url in goneUrls) FirstAnswer.GONE else FirstAnswer.AVAILABLE, files.drop(index + 1), known, 0)
                    break
                }
                answer ?: Asked(null, emptyList(), known, 0)
            },
            handOver = { files ->
                files.filter { it.url !in knownGone }.forEach { requests += it.url }
                true
            },
            needsAsking = { it.url !in knownGone },
            settleGone = { files -> files.forEach { settled += it.url } },
            stopped = { false },
            triage = PostTriage(predictAfter),
        )
    }

    private fun post(id: String, date: String?, files: Int) = PostDomain.default().copy(
        id = id,
        title = id,
        published = date?.let { "${it}T10:00:00" },
        added = null,
        file = null,
        attachments = (1..files).map { AttachmentDomain(server = null, path = "/$id/$it.png", name = "$it.png") },
    )

    private fun plan(posts: List<PostDomain>): List<PlannedDownload> = planDownloads(
        postsNewestFirst = posts,
        selected = setOf(PawFileKind.IMAGE),
        urlOf = { "https://files.example${it.path}" },
        numberFromOldest = true,
    )

    private fun url(post: String, file: Int) = "https://files.example/$post/$file.png"

    /** New posts are there; every file of the old ones is gone, as measured on real creators. */
    private val feed = listOf(
        post("n2", "2026-10-01", 2),
        post("n1", "2026-05-01", 2),
        post("o4", "2023-08-01", 3),
        post("o3", "2023-02-01", 2),
        post("o2", "2022-11-01", 2),
        post("o1", "2022-01-01", 1),
    )
    private val oldGone = setOf(
        url("o4", 1), url("o4", 2), url("o4", 3),
        url("o3", 1), url("o3", 2),
        url("o2", 1), url("o2", 2),
        url("o1", 1),
    )

    @Test
    fun newestPostsGoFirstButKeepTheirNumbers() {
        val order = postsNewestFirst(plan(feed), feed.shuffled(java.util.Random(3)))
        assertEquals(listOf("n2", "n1", "o4", "o3", "o2", "o1"), order.map { it.first })
        assertEquals("the oldest is still number 1", 1, order.last().second.single().postIndex)
        assertEquals(6, order.first().second.first().postIndex)
        assertEquals("files of a post keep their order", listOf(1, 2), order.first().second.map { it.fileIndex })
    }

    @Test
    fun undatedPostsGoLastAsTheyCame() {
        val posts = listOf(post("a", null, 1), post("b", "2025-01-01", 1), post("c", null, 1), post("d", "2026-01-01", 1))
        assertEquals(listOf("d", "b", "a", "c"), newestFirst(posts).map { it.id })
    }

    @Test
    fun goneOldPostsWaitForTheEndAndAreSettledThere() = runBlocking {
        val source = Source(oldGone)
        val walk = source.walk(predictAfter = 3)
        assertTrue(walk.walk(postsNewestFirst(plan(feed), feed)))

        assertEquals(
            "new posts whole first; then one file of each old post, until three in a row were gone",
            listOf(url("n2", 1), url("n2", 2), url("n1", 1), url("n1", 2), url("o4", 1), url("o3", 1), url("o2", 1)),
            source.requests,
        )
        assertEquals("o1 is left unasked", listOf("o4", "o3", "o2", "o1"), walk.deferred.map { it.postId })
        assertEquals(0, walk.postsGone)

        source.requests.clear()
        walk.recheck()
        assertEquals(
            "at the end: a second file of each (a second 'gone' settles it); o1 has only one",
            listOf(url("o4", 2), url("o3", 2), url("o2", 2), url("o1", 1)),
            source.requests,
        )
        assertEquals("o4's third file is written down without asking", listOf(url("o4", 3)), source.settled)
        assertEquals(4, walk.postsGone)
        assertEquals(0, walk.recovered)
    }

    @Test
    fun aPostLeftForTheEndThatIsThereAfterAllIsDownloaded() = runBlocking {
        /** o4's first file is gone but the others are there. */
        val source = Source(oldGone - url("o4", 2) - url("o4", 3))
        val walk = source.walk(predictAfter = 3)
        walk.walk(postsNewestFirst(plan(feed), feed))
        source.requests.clear()
        walk.recheck()
        assertEquals(url("o4", 2), source.requests.first())
        assertEquals("the rest of it follows", url("o4", 3), source.requests[1])
        assertEquals(1, walk.recovered)
        assertEquals(3, walk.postsGone)
        assertTrue(url("o4", 3) !in source.settled)
    }

    @Test
    fun anAvailablePostBetweenGoneOnesKeepsThePredictionOff() = runBlocking {
        val mixed = listOf(
            post("g3", "2026-09-01", 2),
            post("g2", "2026-08-01", 2),
            post("ok", "2026-07-01", 1),
            post("g1", "2026-06-01", 2),
            post("g0", "2026-05-01", 2),
        )
        val gone = setOf(url("g3", 1), url("g3", 2), url("g2", 1), url("g2", 2), url("g1", 1), url("g1", 2), url("g0", 1), url("g0", 2))
        val source = Source(gone)
        val walk = source.walk(predictAfter = 3)
        walk.walk(postsNewestFirst(plan(mixed), mixed))
        assertEquals("every post was asked once: never three gone in a row", listOf(url("g3", 1), url("g2", 1), url("ok", 1), url("g1", 1), url("g0", 1)), source.requests)
        assertEquals(listOf(1, 1, 1, 1), walk.deferred.map { it.goneAnswers })
    }

    @Test
    fun aFileAlreadyKnownGonePlusANewGoneSettleThePostAtOnce() = runBlocking {
        val one = listOf(post("p", "2024-01-01", 4))
        val source = Source(goneUrls = setOf(url("p", 2), url("p", 3), url("p", 4)), knownGone = setOf(url("p", 1)))
        val walk = source.walk()
        walk.walk(postsNewestFirst(plan(one), one))
        assertEquals("the known one costs nothing; one request", listOf(url("p", 2)), source.requests)
        assertEquals("two 'gone' answers: settled, not left for the end", 1, walk.postsGone)
        assertTrue(walk.deferred.isEmpty())
        assertEquals(listOf(url("p", 3), url("p", 4)), source.settled)
    }

    @Test
    fun aPostWhollyKnownGoneCostsNothingButCountsTowardsThePrediction() = runBlocking {
        val posts = listOf(post("a", "2024-03-01", 2), post("b", "2024-02-01", 1), post("c", "2024-01-01", 1), post("d", "2023-01-01", 2))
        val known = setOf(url("a", 1), url("a", 2), url("b", 1), url("c", 1))
        val source = Source(goneUrls = setOf(url("d", 1), url("d", 2)), knownGone = known)
        val walk = source.walk(predictAfter = 3)
        walk.walk(postsNewestFirst(plan(posts), posts))
        assertTrue("nothing asked for a, b, c; d is left for the end unasked", source.requests.isEmpty())
        assertEquals(listOf("d"), walk.deferred.map { it.postId })
    }

    @Test
    fun firstAnswers() {
        fun row(status: Int, reason: Int = 0, bytes: Long = 0) = DownloadRow(1, status, reason, null, bytes, 0, 0)
        assertEquals(FirstAnswer.AVAILABLE, firstAnswerOf(row(DownloadManager.STATUS_SUCCESSFUL)))
        assertEquals(FirstAnswer.AVAILABLE, firstAnswerOf(row(DownloadManager.STATUS_RUNNING, bytes = 1)))
        assertNull("connected, nothing yet", firstAnswerOf(row(DownloadManager.STATUS_RUNNING)))
        assertNull(firstAnswerOf(row(DownloadManager.STATUS_PENDING)))
        assertNull(firstAnswerOf(null))
        assertEquals(FirstAnswer.GONE, firstAnswerOf(row(DownloadManager.STATUS_FAILED, 404)))
        assertEquals(FirstAnswer.GONE, firstAnswerOf(row(DownloadManager.STATUS_FAILED, 410)))
        assertEquals("busy says nothing about the post", FirstAnswer.UNKNOWN, firstAnswerOf(row(DownloadManager.STATUS_FAILED, 429)))
        assertEquals(FirstAnswer.UNKNOWN, firstAnswerOf(row(DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_TO_RETRY)))
    }
}
