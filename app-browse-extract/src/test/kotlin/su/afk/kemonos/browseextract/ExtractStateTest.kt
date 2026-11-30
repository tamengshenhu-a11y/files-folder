package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.browseextract.extract.ArchiveFilter
import su.afk.kemonos.browseextract.extract.ArchiveItem
import su.afk.kemonos.browseextract.extract.ArchiveStatus
import su.afk.kemonos.browseextract.extract.ExtractState
import su.afk.kemonos.browseextract.extract.derive

class ExtractStateTest {

    private fun item(name: String, creator: String?, status: ArchiveStatus) =
        ArchiveItem(path = "/r/$name", name = name, creator = creator, folder = "", size = 1, modified = 0, status = status)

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
    fun `query matches the archive or the creator, counts ignore it`() {
        val state = ExtractState(items = items, filter = ArchiveFilter.ALL, query = " RINGO ").derive()

        assertEquals(listOf("c.7z", "d.rar"), state.shown.map { it.name })
        assertEquals(1, state.eligible)
        assertEquals(5, state.counts[ArchiveFilter.ALL])
    }
}
