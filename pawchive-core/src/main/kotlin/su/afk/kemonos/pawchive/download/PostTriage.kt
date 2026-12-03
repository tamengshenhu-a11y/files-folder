package su.afk.kemonos.pawchive.download

import android.app.DownloadManager
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.download.api.DownloadFailures
import su.afk.kemonos.download.api.DownloadRow

/**
 * What a post is, for a queue that should not spend its time on what cannot
 * be had.
 *
 * - **No work** ([planDownloads] gives it no file): notices, text-only posts,
 *   paid posts the archive has only the title of. Decided from the post list
 *   alone; no request is made for them.
 * - **Work that cannot be downloaded**: the post lists files, but the source
 *   answers "not here" (404, 410 — [DownloadFailures.isGone]) — the archive
 *   has lost them. Measured on real creators (2026-12-01), a post's files are
 *   gone all together or not at all, and the older the post, the likelier.
 * - **Work that can be downloaded**: the first file starts to arrive.
 *
 * "Busy" (429, 5xx), a broken connection and the like say nothing about the
 * post: those files are tried as usual.
 *
 * The queue goes newest first. A post whose first file answers "gone" is left
 * for the end at once, and after [predictAfter] such posts in a row the older
 * ones are left for the end without asking. At the end each of them is asked
 * once more (another file of it): a second "gone" settles the post, and its
 * remaining files are written down as gone without asking ([confirmGoneAfter]
 * answers in all); anything else and the rest of it is downloaded.
 */
class PostTriage(private val predictAfter: Int = PREDICT_AFTER) {
    private var goneInARow = 0

    /** Older posts are expected to be gone too: leave them for the end without asking. */
    val predictsGone: Boolean get() = goneInARow >= predictAfter

    fun available() {
        goneInARow = 0
    }

    fun gone() {
        goneInARow++
    }

    companion object {
        /** Posts in a row whose files are gone before older ones are left for the end unasked. */
        const val PREDICT_AFTER = 3

        /** "Gone" answers (different files of one post) that settle it. */
        const val CONFIRM_GONE_AFTER = 2
    }
}

/** How a post's first file answered. */
enum class FirstAnswer {
    /** It arrived, or is arriving. */
    AVAILABLE,

    /** 404 / 410: the source does not have it. */
    GONE,

    /** Busy, broken, refused for another reason, or no answer in time: says nothing about the post. */
    UNKNOWN,
}

/**
 * The first answer a handed-over file got; null while it has none yet.
 * A file waiting out a "busy" answer has an answer: [FirstAnswer.UNKNOWN].
 */
fun firstAnswerOf(row: DownloadRow?): FirstAnswer? {
    row ?: return null
    return when (row.status) {
        DownloadManager.STATUS_SUCCESSFUL -> FirstAnswer.AVAILABLE
        DownloadManager.STATUS_RUNNING -> if (row.bytesSoFar > 0) FirstAnswer.AVAILABLE else null
        DownloadManager.STATUS_FAILED -> if (DownloadFailures.isGone(row.reason)) FirstAnswer.GONE else FirstAnswer.UNKNOWN
        DownloadManager.STATUS_PAUSED -> FirstAnswer.UNKNOWN
        else -> null
    }
}

/**
 * The planned files post by post, newest post first; a post's files keep
 * their order. Only the order of asking changes: [PlannedDownload.postIndex]
 * (the number in the file name) still counts from the oldest.
 */
fun postsNewestFirst(planned: List<PlannedDownload>, posts: List<PostDomain>): List<Pair<String, List<PlannedDownload>>> {
    val byPost = LinkedHashMap<String, MutableList<PlannedDownload>>()
    planned.forEach { byPost.getOrPut(it.postId) { mutableListOf() } += it }
    val order = newestFirst(posts).map { it.id }
    val known = order.filter { it in byPost }
    /** Files of posts not in the list (should not happen) go last, as planned. */
    val rest = byPost.keys.filter { it !in order.toSet() }
    return (known + rest).map { it to byPost.getValue(it) }
}

/** Newest first by date ([PostDomain.published], else [PostDomain.added]); undated ones last, as they came. */
fun newestFirst(posts: List<PostDomain>): List<PostDomain> =
    posts.withIndex()
        .sortedWith(compareByDescending<IndexedValue<PostDomain>> { it.value.published ?: it.value.added ?: "" }.thenBy { it.index })
        .map { it.value }

/** A post's first file asked for: its [answer] (null: none was asked) and the files after it. */
data class Asked(
    val answer: FirstAnswer?,
    val rest: List<PlannedDownload>,
    val knownGone: Int,
    val had: Int,
    val stopped: Boolean = false,
)

/** A post left for the end, with the "gone" answers it already gave. */
data class DeferredPost(val postId: String, val files: List<PlannedDownload>, val goneAnswers: Int)

/**
 * The queue's walk over the posts ([PostTriage]): which to download now, which
 * to leave for the end, and the end. The requests are the worker's.
 *
 * @param askFirst hands files over in order until one is asked for, and waits for its first answer.
 * @param handOver hands the rest of a post over; false: the queue was stopped.
 * @param needsAsking the file would cost a request (not had, not known gone).
 * @param settleGone writes down a settled post's files as gone, unasked.
 */
class PostWalk(
    private val askFirst: suspend (List<PlannedDownload>) -> Asked,
    private val handOver: suspend (List<PlannedDownload>) -> Boolean,
    private val needsAsking: (PlannedDownload) -> Boolean,
    private val settleGone: suspend (List<PlannedDownload>) -> Unit,
    private val stopped: () -> Boolean,
    private val log: (postId: String, verdict: String) -> Unit = { _, _ -> },
    private val triage: PostTriage = PostTriage(),
) {
    val deferred = mutableListOf<DeferredPost>()

    /** Posts settled as gone. */
    var postsGone = 0
        private set

    /** Posts left for the end that came after all. */
    var recovered = 0
        private set

    /** Newest post first. @return false: stopped on the way. */
    suspend fun walk(posts: List<Pair<String, List<PlannedDownload>>>): Boolean {
        for ((postId, files) in posts) {
            if (stopped()) return false
            if (triage.predictsGone && files.any(needsAsking)) {
                deferred += DeferredPost(postId, files, goneAnswers = 0)
                log(postId, "left for the end unasked")
                continue
            }
            val asked = askFirst(files)
            if (asked.stopped) return false
            var going = true
            val verdict = when (asked.answer) {
                FirstAnswer.GONE -> {
                    triage.gone()
                    val answers = asked.knownGone + 1
                    when {
                        asked.rest.none(needsAsking) -> {
                            postsGone++
                            "gone"
                        }
                        answers >= PostTriage.CONFIRM_GONE_AFTER -> {
                            settleGone(asked.rest)
                            postsGone++
                            "gone (settled)"
                        }
                        else -> {
                            deferred += DeferredPost(postId, asked.rest, answers)
                            "gone: left for the end"
                        }
                    }
                }
                FirstAnswer.AVAILABLE -> {
                    triage.available()
                    going = handOver(asked.rest)
                    "available"
                }
                FirstAnswer.UNKNOWN -> {
                    going = handOver(asked.rest)
                    "no answer"
                }
                null -> when {
                    asked.had > 0 -> {
                        triage.available()
                        "had"
                    }
                    asked.knownGone > 0 -> {
                        triage.gone()
                        "known gone"
                    }
                    else -> "nothing asked"
                }
            }
            log(postId, verdict)
            if (!going) return false
        }
        return true
    }

    /**
     * The posts left for the end, one more file each: a second "gone" settles
     * the post (its rest written down, never asked); anything else, the rest comes.
     */
    suspend fun recheck(progress: suspend (done: Int, of: Int) -> Unit = { _, _ -> }) {
        for ((index, post) in deferred.withIndex()) {
            if (stopped()) return
            progress(index + 1, deferred.size)
            var answers = post.goneAnswers
            var rest = post.files
            var verdict = "nothing asked"
            while (true) {
                val asked = askFirst(rest)
                if (asked.stopped) return
                answers += asked.knownGone
                if (asked.answer == FirstAnswer.GONE) {
                    answers++
                    rest = asked.rest
                    if (answers >= PostTriage.CONFIRM_GONE_AFTER || rest.none(needsAsking)) {
                        settleGone(rest)
                        postsGone++
                        verdict = "gone (settled after $answers answers)"
                        break
                    }
                    continue
                }
                if (asked.answer != null) {
                    if (asked.answer == FirstAnswer.AVAILABLE) recovered++
                    verdict = if (asked.answer == FirstAnswer.AVAILABLE) "available after all" else "no answer"
                    handOver(asked.rest)
                } else if (answers > 0 && asked.had == 0) {
                    postsGone++
                    verdict = "gone"
                }
                break
            }
            log(post.postId, "recheck: $verdict")
        }
    }
}
