package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.FileDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.fileKindCounts
import su.afk.kemonos.pawchive.download.planDownloads
import su.afk.kemonos.pawchive.posts.postPreviewText

class PawDownloadPlanTest {

    @Test
    fun classifiesGifApartFromImagesAndIgnoresUnknownTypes() {
        assertEquals(PawFileKind.GIF, PawFileKind.classify("loop.GIF", "https://cdn/x"))
        assertEquals(PawFileKind.IMAGE, PawFileKind.classify("cover.JPEG", "https://cdn/x"))
        assertEquals(PawFileKind.VIDEO, PawFileKind.classify(null, "https://cdn/clip.mp4?f=1"))
        assertEquals(PawFileKind.ZIP, PawFileKind.classify("pack.zip", "https://cdn/x"))
        assertEquals(PawFileKind.RAR, PawFileKind.classify("pack.rar", "https://cdn/x"))
        assertNull(PawFileKind.classify("notes.txt", "https://cdn/notes.txt"))
        assertEquals(PawFileKind.SEVEN_Z, PawFileKind.classify("archive.7z", "https://cdn/archive.7z"))
    }

    @Test
    fun numbersPostsFromOldestAndKeepsOnlySelectedKinds() {
        val older = post(
            id = "old",
            title = "Older",
            files = listOf("a.jpg" to "/a.jpg", "b.mp4" to "/b.mp4", "c.zip" to "/c.zip"),
        )
        val newer = post(
            id = "new",
            title = "Newer",
            files = listOf("d.gif" to "/d.gif", "e.rar" to "/e.rar"),
        )

        val planned = planDownloads(
            postsNewestFirst = listOf(newer, older),
            selected = setOf(PawFileKind.IMAGE, PawFileKind.VIDEO),
            urlOf = { "https://files.example${it.path}" },
            numberFromOldest = true,
        )

        assertEquals(listOf("a.jpg", "b.mp4"), planned.map { it.sourceName })
        assertEquals(listOf(1, 1), planned.map { it.postIndex })
        assertEquals(listOf(1, 2), planned.map { it.fileIndex })
        assertTrue(planned.all { it.postId == "old" })
    }

    @Test
    fun singlePostDoesNotInventAFeedIndex() {
        val only = post(id = "p", title = "One", files = listOf("a.zip" to "/a.zip"))

        val planned = planDownloads(
            postsNewestFirst = listOf(only),
            selected = PawFileKind.ALL,
            urlOf = { "https://files.example${it.path}" },
            numberFromOldest = false,
        )

        assertEquals(1, planned.size)
        assertNull(planned.single().postIndex)
        assertEquals(1, planned.single().fileIndex)
    }

    @Test
    fun emptySelectionDownloadsNothingAndCoverIsNotDuplicated() {
        val withCover = PostDomain.default().copy(
            id = "c",
            file = FileDomain(name = "cover.png", path = "/cover.png"),
            attachments = listOf(
                AttachmentDomain(server = null, path = "/cover.png", name = "cover.png"),
                AttachmentDomain(server = null, path = "/extra.rar", name = "extra.rar"),
            ),
        )

        assertTrue(
            planDownloads(
                postsNewestFirst = listOf(withCover),
                selected = emptySet(),
                urlOf = { "https://files.example${it.path}" },
                numberFromOldest = true,
            ).isEmpty()
        )

        val planned = planDownloads(
            postsNewestFirst = listOf(withCover),
            selected = PawFileKind.ALL,
            urlOf = { "https://files.example${it.path}" },
            numberFromOldest = true,
        )

        assertEquals(listOf("cover.png", "extra.rar"), planned.map { it.sourceName })
        assertEquals(mapOf(PawFileKind.IMAGE to 1, PawFileKind.RAR to 1), withCover.fileKindCounts())
    }

    @Test
    fun previewStripsMarkup() {
        val post = PostDomain.default().copy(
            substring = null,
            content = "<p>Hello&nbsp;&amp; <b>there</b></p>",
        )

        assertEquals("Hello & there", postPreviewText(post))
    }

    private fun post(id: String, title: String, files: List<Pair<String, String>>): PostDomain =
        PostDomain.default().copy(
            id = id,
            title = title,
            published = "2024-03-04T12:00:00",
            file = null,
            attachments = files.map { (name, path) ->
                AttachmentDomain(server = null, path = path, name = name)
            },
        )
}
