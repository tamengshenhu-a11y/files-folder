package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.domain.MediaUrlScheme
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.pawchive.download.DownloadGeneration
import su.afk.kemonos.pawchive.download.pawchiveFileUrl
import su.afk.kemonos.pawchive.download.shouldEnqueueDownload

class DownloadQueueTest {

    @Test
    fun cancelAllLeavesTheOldRunWithNothingToEnqueue() {
        var generation = 0
        val gate = DownloadGeneration(read = { generation }, write = { generation = it })
        val token = gate.current()

        gate.cancel()

        assertFalse(gate.isCurrent(token))
        assertFalse(
            shouldEnqueueDownload(
                runIsCurrent = gate.isCurrent(token),
                url = "https://n1.pawchive.pw/data/ab/file.jpg?f=file.jpg",
                blockedUrls = emptySet(),
            )
        )
    }

    @Test
    fun aForgottenUrlIsNotEnqueuedAgainUntilANewRunAsks() {
        val url = "https://file.pawchive.pw/data/ab/file.jpg?f=file.jpg"
        val blocked = setOf(url.substringBefore('?'))

        assertFalse(shouldEnqueueDownload(runIsCurrent = true, url = url, blockedUrls = blocked))
        assertTrue(shouldEnqueueDownload(runIsCurrent = true, url = url, blockedUrls = emptySet()))
    }

    @Test
    fun pawchiveFileUrlIgnoresTheShardHostThatReturns404() {
        val attachment = AttachmentDomain(
            server = "https://n3.pawchive.pw",
            path = "/ab/file.jpg",
            name = "file.jpg",
        )

        assertEquals(
            "https://file.pawchive.pw/data/ab/file.jpg?f=file.jpg",
            attachment.pawchiveFileUrl("https://file.pawchive.pw", MediaUrlScheme.DATA_PREFIXED),
        )
    }
}
