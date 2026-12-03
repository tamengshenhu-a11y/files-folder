package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.pawchive.levels.PawLevel
import su.afk.kemonos.pawchive.levels.PawLevelSetting
import su.afk.kemonos.pawchive.levels.PawSortKey
import su.afk.kemonos.pawchive.levels.arrangePosts
import su.afk.kemonos.pawchive.levels.sortCreators

class PawLevelsTest {

    private fun creator(name: String, updated: String, seq: Int) = FavoriteArtist(
        favedSeq = seq, id = name, indexed = "", lastImported = "", name = name,
        publicId = name, relationId = 0, service = "fanbox", updated = updated,
    )

    private fun post(id: String, title: String?, published: String?) =
        PostDomain.default().copy(id = id, title = title, published = published, added = null)

    private val creators = listOf(
        creator("beta", "2026-03-01", 1),
        creator("Alpha", "2026-01-01", 3),
        creator("gamma", "2026-02-01", 2),
    )

    @Test
    fun `creators sort by each key and direction`() {
        assertEquals(listOf("Alpha", "beta", "gamma"), sortCreators(creators, PawLevelSetting(PawSortKey.NAME, true)).map { it.name })
        assertEquals(listOf("gamma", "beta", "Alpha"), sortCreators(creators, PawLevelSetting(PawSortKey.NAME, false)).map { it.name })
        assertEquals(listOf("beta", "gamma", "Alpha"), sortCreators(creators, PawLevelSetting(PawSortKey.ADDED, false)).map { it.name })
        assertEquals(listOf("beta", "gamma", "Alpha"), sortCreators(creators, PawLevelSetting(PawSortKey.FAVORITED, true)).map { it.name })
    }

    @Test
    fun `posts filter by title and sort`() {
        val posts = listOf(
            post("1", "Summer pin-up", "2026-07-01T00:00:00"),
            post("2", "Winter set", "2026-12-01T00:00:00"),
            post("3", "summer sketches", "2026-06-01T00:00:00"),
            post("4", null, "2026-01-01T00:00:00"),
        )
        assertEquals(listOf("2", "1", "3", "4"), arrangePosts(posts, PawLevelSetting()).map { it.id })
        assertEquals(listOf("3", "1"), arrangePosts(posts, PawLevelSetting(PawSortKey.ADDED, true, query = " SUMMER ")).map { it.id })
        assertEquals(listOf("4", "1", "3", "2"), arrangePosts(posts, PawLevelSetting(PawSortKey.NAME, true)).map { it.id })
    }

    @Test
    fun `a key the level lacks becomes the date`() {
        val favourites = PawLevelSetting(PawSortKey.FAVORITED, ascending = true, query = "a")
        assertEquals(favourites, favourites.fitFor(PawLevel.CREATOR))
        assertEquals(PawLevelSetting(PawSortKey.ADDED, ascending = true, query = "a"), favourites.fitFor(PawLevel.POST))
        assertEquals(listOf(PawLevel.POST), PawLevel.CREATOR.below())
        assertTrue(PawLevel.POST.below().isEmpty())
    }

    @Test
    fun `picking the same key flips the direction`() {
        val byDate = PawLevelSetting()
        assertTrue(byDate.pick(PawSortKey.ADDED).ascending)
        val byName = byDate.pick(PawSortKey.NAME)
        assertEquals(PawSortKey.NAME, byName.key)
        assertTrue(byName.ascending)
        assertFalse(byName.pick(PawSortKey.NAME).ascending)
    }
}
