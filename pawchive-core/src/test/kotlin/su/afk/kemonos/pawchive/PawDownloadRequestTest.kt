package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawFileKind

class PawDownloadRequestTest {

    private fun batch(path: String) = PawDownloadRequest(
        service = "fanbox",
        creatorId = "123",
        creatorName = "hamu",
        postId = null,
        kinds = setOf(PawFileKind.IMAGE, PawFileKind.ZIP),
        runToken = 4,
        batchPath = path,
    )

    @Test
    fun `a batch of chosen posts survives the trip through WorkManager data`() {
        val request = batch("/cache/paw-post-handoff/fanbox-123-batch-ab.json")
        assertEquals(request, PawDownloadRequest.from(request.toWorkData()))
    }

    @Test
    fun `each batch is its own work, apart from the whole-creator run`() {
        val whole = batch("").copy(batchPath = null)
        val first = batch("/a.json")
        val second = batch("/b.json")
        assertNotEquals(first.uniqueName(), second.uniqueName())
        assertNotEquals(whole.uniqueName(), first.uniqueName())
        assertEquals(first.uniqueName(), batch("/a.json").uniqueName())
    }
}
