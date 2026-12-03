package su.afk.kemonos.vault

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.SortKey

class LevelsTest {

    @Test
    fun `levels follow the save layout`() {
        /** creator/post/file */
        assertEquals(Level.CREATOR, Level.at(0, 0))
        assertEquals(Level.POST, Level.at(1, 0))
        assertEquals(Level.FILES, Level.at(2, 0))
        assertEquals(Level.INNER, Level.at(3, 0))
        assertEquals(Level.INNER, Level.at(7, 0))
        /** service/creator/post/file */
        assertEquals(Level.SERVICE, Level.at(0, 1))
        assertEquals(Level.CREATOR, Level.at(1, 1))
        assertEquals(Level.POST, Level.at(2, 1))
        assertEquals(Level.FILES, Level.at(3, 1))
        /** post/file */
        assertEquals(Level.POST, Level.at(0, null))
        assertEquals(Level.FILES, Level.at(1, null))
        assertEquals(Level.INNER, Level.at(2, null))
    }

    @Test
    fun `only levels of the layout are offered`() {
        assertEquals(listOf(Level.POST, Level.FILES, Level.INNER), Level.present(null))
        assertEquals(listOf(Level.CREATOR, Level.POST, Level.FILES, Level.INNER), Level.present(0))
        assertEquals(Level.entries.toList(), Level.present(1))
    }

    @Test
    fun `each level keeps its own setting`() {
        val byDate = LevelSetting(key = SortKey.ADDED, ascending = false)
        val pictures = LevelSetting(extensions = setOf("jpg", "png"))
        val settings = LevelSettings()
            .with(Level.CREATOR, byDate)
            .with(Level.FILES, pictures)
        assertEquals(byDate, settings[Level.CREATOR])
        assertEquals(pictures, settings[Level.FILES])
        assertEquals(LevelSetting(), settings[Level.POST])
        assertEquals(listOf(Level.CREATOR, Level.FILES), settings.changed())
        assertTrue(settings[Level.FILES].isFiltered)
        assertFalse(settings[Level.CREATOR].isFiltered)
    }

    @Test
    fun `apply below copies to every lower level and leaves upper ones`() {
        val bySize = LevelSetting(key = SortKey.SIZE, ascending = false, query = "a")
        val upper = LevelSetting(key = SortKey.ADDED)
        val settings = LevelSettings()
            .with(Level.SERVICE, upper)
            .with(Level.POST, bySize)
            .with(Level.FILES, LevelSetting(extensions = setOf("zip")))
            .applyBelow(Level.POST)
        assertEquals(upper, settings[Level.SERVICE])
        assertEquals(LevelSetting(), settings[Level.CREATOR])
        assertEquals(bySize, settings[Level.POST])
        assertEquals(bySize, settings[Level.FILES])
        assertEquals(bySize, settings[Level.INNER])
    }

    @Test
    fun `picking the same key flips the direction`() {
        val start = LevelSetting()
        val flipped = start.pick(SortKey.NAME)
        assertFalse(flipped.ascending)
        val bySize = flipped.pick(SortKey.SIZE)
        assertEquals(SortKey.SIZE, bySize.key)
        assertFalse(bySize.ascending)
        assertTrue(bySize.pick(SortKey.FORMAT).ascending)
    }

    @Test
    fun `settings survive being stored`() {
        val json = Json { ignoreUnknownKeys = true }
        val settings = LevelSettings()
            .with(Level.CREATOR, LevelSetting(key = SortKey.ADDED, ascending = false))
            .with(Level.FILES, LevelSetting(extensions = setOf("gif"), query = "表紙"))
            .applyBelow(Level.FILES)
        val text = json.encodeToString(LevelSettings.serializer(), settings)
        assertEquals(settings, json.decodeFromString(LevelSettings.serializer(), text))
    }
}
