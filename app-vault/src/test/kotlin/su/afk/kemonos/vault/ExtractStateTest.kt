package su.afk.kemonos.vault

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.vault.extract.ArchiveFilter
import su.afk.kemonos.vault.extract.ArchiveItem
import su.afk.kemonos.vault.extract.ArchiveStatus
import su.afk.kemonos.vault.extract.ExtractState
import su.afk.kemonos.vault.extract.derive
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.SortKey

class ExtractStateTest {

    private fun item(name: String, creator: String?, status: ArchiveStatus, post: String = "p", size: Long = 1, modified: Long = 0) =
        ArchiveItem(
            path = "/r/$name", name = name, creator = creator, folder = "${creator.orEmpty()}/$post",
            size = size, modified = modified, status = status, post = post,
        )

    private val items = listOf(
        item("a.zip", "hamu", ArchiveStatus.LOCKED),
        item("b.zip", "hamu", ArchiveStatus.DONE),
        item("c.7z", "ringo", ArchiveStatus.OPEN),
        item("d.rar", "ringo", ArchiveStatus.UNSUPPORTED),
        item("e.zip", null, ArchiveStatus.CHECKING),
    )

    @Test
    fun `waiting hides done archives and bulk skips the ones it cannot open`() {
        val state = ExtractState(items = items, filter = ArchiveFilter.WAITING).derive()

        assertEquals(listOf("a.zip", "c.7z", "d.rar", "e.zip"), state.shown.map { it.name })
        assertEquals(listOf("hamu", "ringo", null), state.groups.map { it.first })
        assertEquals(3, state.eligible)
        assertEquals(
            mapOf(ArchiveFilter.WAITING to 4, ArchiveFilter.LOCKED to 1, ArchiveFilter.DONE to 1, ArchiveFilter.ALL to 5),
            state.counts,
        )
    }

    @Test
    fun `a creator level query keeps that creator, counts ignore it`() {
        val levels = LevelSettings().with(Level.CREATOR, LevelSetting(query = " RINGO "))
        val state = ExtractState(items = items, filter = ArchiveFilter.ALL, levels = levels).derive()

        assertEquals(listOf("c.7z", "d.rar"), state.shown.map { it.name })
        assertEquals(1, state.eligible)
        assertEquals(5, state.counts[ArchiveFilter.ALL])
    }

    @Test
    fun `each level sorts and filters its own part`() {
        val list = listOf(
            item("x1.zip", "aki", ArchiveStatus.OPEN, post = "post-a", size = 5, modified = 10),
            item("x2.7z", "aki", ArchiveStatus.OPEN, post = "post-b", size = 1, modified = 30),
            item("x3.zip", "aki", ArchiveStatus.OPEN, post = "post-b", size = 9, modified = 20),
            item("y1.zip", "zen", ArchiveStatus.OPEN, post = "post-a", size = 2, modified = 99),
        )
        val levels = LevelSettings()
            /** Creators: newest first. */
            .with(Level.CREATOR, LevelSetting(key = SortKey.ADDED, ascending = false))
            /** Posts: by name, backwards. */
            .with(Level.POST, LevelSetting(key = SortKey.NAME, ascending = false))
            /** Archives: biggest first, zip only. */
            .with(Level.FILES, LevelSetting(key = SortKey.SIZE, ascending = false, extensions = setOf("zip")))
        val state = ExtractState(items = list, filter = ArchiveFilter.ALL, levels = levels).derive()

        assertEquals(listOf("zen", "aki"), state.groups.map { it.first })
        assertEquals(listOf("y1.zip", "x3.zip", "x1.zip"), state.shown.map { it.name })
    }

    @Test
    fun `settings applied below reach the archives`() {
        val list = listOf(
            item("b.zip", "aki", ArchiveStatus.OPEN, size = 1),
            item("a.zip", "aki", ArchiveStatus.OPEN, size = 2),
        )
        val levels = LevelSettings()
            .with(Level.POST, LevelSetting(key = SortKey.SIZE, ascending = false))
            .applyBelow(Level.POST)
        val state = ExtractState(items = list, filter = ArchiveFilter.ALL, levels = levels).derive()

        assertEquals(listOf("a.zip", "b.zip"), state.shown.map { it.name })
    }
}
