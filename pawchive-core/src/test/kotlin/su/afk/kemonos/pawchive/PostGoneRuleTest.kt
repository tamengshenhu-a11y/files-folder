package su.afk.kemonos.pawchive

import android.app.DownloadManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.download.api.DownloadRow
import su.afk.kemonos.pawchive.download.PostGoneRule

class PostGoneRuleTest {

    private fun row(id: Long, status: Int, reason: Int = 0) = DownloadRow(id, status, reason, null, 0, 0, 0)

    @Test
    fun `two files of a post not found and none came - the rest is left`() = runBlocking {
        val rule = PostGoneRule()
        val rows = mapOf(1L to row(1, DownloadManager.STATUS_FAILED, 404), 2L to row(2, DownloadManager.STATUS_FAILED, 404))
        rule.handed("p", 1)
        assertFalse("one is not enough", rule.looksGone("p") { ids -> rows.filterKeys { it in ids } })
        rule.handed("p", 2)
        assertTrue(rule.looksGone("p") { ids -> rows.filterKeys { it in ids } })
        assertFalse("another post is its own", rule.looksGone("q") { emptyMap() })
    }

    @Test
    fun `one file that came keeps the post going`() = runBlocking {
        val rule = PostGoneRule()
        val rows = mapOf(
            1L to row(1, DownloadManager.STATUS_FAILED, 404),
            2L to row(2, DownloadManager.STATUS_SUCCESSFUL),
            3L to row(3, DownloadManager.STATUS_FAILED, 410),
        )
        listOf(1L, 2L, 3L).forEach { rule.handed("p", it) }
        assertFalse(rule.looksGone("p") { ids -> rows.filterKeys { it in ids } })
    }

    @Test
    fun `busy answers and unfinished files do not count as gone`() = runBlocking {
        val rule = PostGoneRule()
        val rows = mapOf(1L to row(1, DownloadManager.STATUS_FAILED, 429), 2L to row(2, DownloadManager.STATUS_RUNNING))
        rule.handed("p", 1)
        rule.handed("p", 2)
        assertFalse(rule.looksGone("p") { ids -> rows.filterKeys { it in ids } })
    }

    @Test
    fun `files already known to be gone count, so a known post costs no request`() = runBlocking {
        val rule = PostGoneRule()
        rule.knownGone("p")
        rule.knownGone("p")
        assertTrue(rule.looksGone("p") { emptyMap() })
    }

    @Test
    fun `Drive files of a post count apart`() {
        assertEquals("123", PostGoneRule.keyOf("123", "https://file.example.test/data/aa/aa/x.png"))
        assertEquals("123|drive", PostGoneRule.keyOf("123", "gdrive://file/abc"))
    }
}
