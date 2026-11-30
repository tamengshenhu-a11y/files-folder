package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.domain.MediaUrlScheme
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.FileDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.pawchive.home.CreatorSort
import su.afk.kemonos.pawchive.home.sortCreators
import su.afk.kemonos.pawchive.posts.firstPostImagePath
import su.afk.kemonos.ui.uiUtils.format.buildCreatorAvatarUrl
import su.afk.kemonos.ui.uiUtils.format.buildThumbnailUrl

class PawCreatorSortTest {

    @Test
    fun updatedNewestPutsTheLatestFirstAndBlanksLast() {
        val sorted = sortCreators(
            listOf(artist("old", updated = "2024-01-01"), artist("blank", updated = ""), artist("new", updated = "2026-05-01")),
            CreatorSort.UPDATED_NEWEST,
        )

        assertEquals(listOf("new", "old", "blank"), sorted.map { it.id })
    }

    @Test
    fun updatedOldestKeepsBlanksLast() {
        val sorted = sortCreators(
            listOf(artist("new", updated = "2026-05-01"), artist("blank", updated = ""), artist("old", updated = "2024-01-01")),
            CreatorSort.UPDATED_OLDEST,
        )

        assertEquals(listOf("old", "new", "blank"), sorted.map { it.id })
    }

    @Test
    fun favoritedOrderUsesTheSequenceBecauseThereIsNoAddedTime() {
        val creators = listOf(artist("mid", faved = 10), artist("newest", faved = 30), artist("oldest", faved = 1))

        assertEquals(
            listOf("newest", "mid", "oldest"),
            sortCreators(creators, CreatorSort.FAVORITED_NEWEST).map { it.id },
        )
        assertEquals(
            listOf("oldest", "mid", "newest"),
            sortCreators(creators, CreatorSort.FAVORITED_OLDEST).map { it.id },
        )
    }

    @Test
    fun pawchiveCreatorIconUsesTheSamePathAsTheFullApp() {
        assertEquals(
            "https://pawchive.pw/icons/onlyfans/123",
            buildCreatorAvatarUrl(
                imageBaseUrl = "https://pawchive.pw",
                service = "onlyfans",
                creatorId = "123",
                scheme = MediaUrlScheme.DATA_PREFIXED,
            ),
        )
    }

    @Test
    fun firstImageIsTheCoverThenTheFirstImageAttachment() {
        val cover = PostDomain.default().copy(
            file = FileDomain(name = "cover.jpg", path = "/cover.jpg"),
            attachments = listOf(AttachmentDomain(null, "/later.png", "later.png")),
        )
        assertEquals("/cover.jpg", firstPostImagePath(cover))

        val videoThenGif = PostDomain.default().copy(
            file = FileDomain(name = "clip.mp4", path = "/clip.mp4"),
            attachments = listOf(
                AttachmentDomain(null, "/pack.zip", "pack.zip"),
                AttachmentDomain(null, "/anim.gif", "anim.gif"),
                AttachmentDomain(null, "/photo.png", "photo.png"),
            ),
        )
        assertEquals("/anim.gif", firstPostImagePath(videoThenGif))

        val none = PostDomain.default().copy(
            file = FileDomain(name = "clip.mp4", path = "/clip.mp4"),
            attachments = listOf(AttachmentDomain(null, "/pack.rar", "pack.rar")),
        )
        assertEquals(null, firstPostImagePath(none))
    }

    @Test
    fun thumbnailUsesTheImageHostThumbnailPath() {
        assertEquals(
            "https://img.pawchive.pw/thumbnail/data/cover.jpg",
            buildThumbnailUrl(
                imageBaseUrl = "https://img.pawchive.pw",
                path = "/cover.jpg",
                scheme = MediaUrlScheme.DATA_PREFIXED,
            ),
        )
    }

    private fun artist(id: String, updated: String = "2024-01-01", faved: Int = 1) = FavoriteArtist(
        favedSeq = faved,
        id = id,
        indexed = "",
        lastImported = "",
        name = id,
        publicId = id,
        relationId = 1,
        service = "onlyfans",
        updated = updated,
    )
}
