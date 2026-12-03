package su.afk.kemonos.pawchive.download

import su.afk.kemonos.download.api.DownloadFailures
import su.afk.kemonos.download.api.DownloadRow

/**
 * A post whose files the source has lost: after [GONE_IN_A_ROW] of its files
 * answered "not here" (or were already known to be gone) and none came, the
 * rest of it is not asked for in this run.
 *
 * On the S26 (2026-12-01) a creator had 121 posts out of 143 with every file
 * gone and none with some gone and some there: 613 requests, each a "404",
 * and Pawchive started answering "429" to the queue. The files left out are
 * not written down as gone — the next run asks for the first ones again
 * (they are, by then: those cost nothing).
 *
 * Files from Google Drive links count apart from the source's own: a post can
 * lose its attachments and keep its Drive link.
 */
class PostGoneRule {
    private val handed = HashMap<String, MutableList<Long>>()
    private val knownGone = HashMap<String, Int>()

    fun knownGone(post: String) {
        knownGone[post] = (knownGone[post] ?: 0) + 1
    }

    fun handed(post: String, downloadId: Long) {
        handed.getOrPut(post) { mutableListOf() } += downloadId
    }

    /** @param rows how the handed files of this post ended, by id. */
    suspend fun looksGone(post: String, rows: suspend (List<Long>) -> Map<Long, DownloadRow>): Boolean {
        val ids = handed[post].orEmpty()
        val known = knownGone[post] ?: 0
        if (ids.isEmpty()) return known >= GONE_IN_A_ROW
        val states = rows(ids).values
        if (states.any { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL }) return false
        val gone = known + states.count { it.status == android.app.DownloadManager.STATUS_FAILED && DownloadFailures.isGone(it.reason) }
        return gone >= GONE_IN_A_ROW
    }

    companion object {
        const val GONE_IN_A_ROW = 2

        fun keyOf(postId: String, url: String): String =
            if (url.startsWith(su.afk.kemonos.pawchive.drive.DriveUri.SCHEME)) "$postId|drive" else postId
    }
}
