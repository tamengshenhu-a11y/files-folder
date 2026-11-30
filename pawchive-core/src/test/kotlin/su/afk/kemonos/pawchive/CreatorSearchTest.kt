package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.pawchive.home.filterCreators
import su.afk.kemonos.pawchive.home.normalizeForSearch

class CreatorSearchTest {

    private fun creator(name: String, id: String = name.hashCode().toUInt().toString(), service: String = "fanbox") =
        FavoriteArtist(
            favedSeq = 0,
            id = id,
            indexed = "",
            lastImported = "",
            name = name,
            publicId = id,
            relationId = 0,
            service = service,
            updated = "",
        )

    private val hamu = creator("hamu_studio", id = "48211")
    private val ringo = creator("Ringo Works", id = "73002", service = "patreon")
    private val kana = creator("ハムスタジオ", id = "11873")
    private val cafe = creator("Café Lumière", id = "90010")
    private val voiced = creator("がらくた工房", id = "55120")
    private val all = listOf(hamu, ringo, kana, cafe, voiced)

    private fun names(query: String) = filterCreators(all, query).map { it.name }

    @Test
    fun anEmptyQueryShowsEveryoneInTheSameOrder() {
        assertSame(all, filterCreators(all, ""))
        assertSame(all, filterCreators(all, " 　 "))
    }

    @Test
    fun matchesIgnoringCaseAndWidth() {
        assertEquals(listOf("Ringo Works"), names("ringo"))
        assertEquals(listOf("Ringo Works"), names("ＲＩＮＧＯ"))
    }

    @Test
    fun hiraganaFindsKatakanaAndHalfWidthKanaToo() {
        assertEquals(listOf("ハムスタジオ"), names("はむすた"))
        assertEquals(listOf("ハムスタジオ"), names("ﾊﾑｽﾀｼﾞｵ"))
        assertEquals("voiced marks stay: が is not か", listOf("がらくた工房"), names("ガラクタ"))
        assertTrue(names("からくた").isEmpty())
    }

    @Test
    fun accentsAndSeparatorsDoNotGetInTheWay() {
        assertEquals(listOf("Café Lumière"), names("cafe lumiere"))
        assertEquals(listOf("hamu_studio"), names("hamustudio"))
        assertEquals(listOf("hamu_studio"), names("hamu studio"))
    }

    @Test
    fun everyWordHasToMatchInAnyOrder() {
        assertEquals(listOf("Ringo Works"), names("works ringo"))
        assertTrue(names("ringo studio").isEmpty())
    }

    @Test
    fun findsByIdAndByService() {
        assertEquals(listOf("hamu_studio"), names("48211"))
        assertEquals(listOf("Ringo Works"), names("patreon"))
    }

    @Test
    fun normalisationIsStable() {
        assertEquals("はむ すたじお", normalizeForSearch("  ハム・スタジオ  "))
        assertEquals("abc 123", normalizeForSearch("ＡＢＣ　１２３"))
    }
}
