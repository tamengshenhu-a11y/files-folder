package su.afk.kemonos.download.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerPausesTest {

    @Test
    fun `a pause is what the server said, and grows only when it keeps asking`() {
        val pauses = ServerPauses()
        pauses.asked("source", nowMs = 0, retryAfterMs = 10_000)
        assertEquals(10_000L, pauses.untilMs("source"))

        /** Another file answering "busy" inside the same pause: the same request. */
        pauses.asked("source", nowMs = 5_000, retryAfterMs = 10_000)
        assertEquals(15_000L, pauses.untilMs("source"))

        /** Asked again soon after: twice the server's number. */
        pauses.asked("source", nowMs = 20_000, retryAfterMs = 10_000)
        assertEquals(40_000L, pauses.untilMs("source"))
    }

    @Test
    fun `never more than two minutes, and calm again after five`() {
        val pauses = ServerPauses()
        var now = 0L
        val lengths = mutableListOf<Long>()
        repeat(6) {
            pauses.asked("source", now, retryAfterMs = 10_000)
            lengths += pauses.untilMs("source") - now
            now = pauses.untilMs("source") + 1_000
        }
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L, 120_000L, 120_000L), lengths)

        val later = pauses.untilMs("source") + ServerPauses.CALM_MS + 1
        pauses.asked("source", later, retryAfterMs = 10_000)
        assertEquals(later + 10_000L, pauses.untilMs("source"))
    }

    @Test
    fun `one server's pause does not hold another`() {
        val pauses = ServerPauses()
        pauses.asked("source", nowMs = 0, retryAfterMs = 60_000)
        assertEquals(0L, pauses.untilMs("drive"))
    }

    @Test
    fun `no Retry-After means fifteen seconds, and a tiny one is at least ten`() {
        val pauses = ServerPauses()
        pauses.asked("a", nowMs = 0, retryAfterMs = null)
        assertEquals(ServerPauses.DEFAULT_MS, pauses.untilMs("a"))
        pauses.asked("b", nowMs = 0, retryAfterMs = 1_000)
        assertEquals(ServerPauses.MIN_MS, pauses.untilMs("b"))
    }
}
