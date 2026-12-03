package su.afk.kemonos.download.util

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pauses the servers asked for ("429 Too Many Requests", "503"), per server,
 * as the app's own downloader heard them — with the Retry-After they sent.
 *
 * A pause is what the server said, at least [MIN_MS]; a server that asks
 * again soon after one ended gets a longer one each time, up to [MAX_MS].
 * Several files answering "busy" inside one pause are one request, not
 * several.
 *
 * Before this the queue paused 30 s, then a minute, two, four, five — on
 * every answer, whatever the server said. On the S26 (2026-12-01) a creator
 * queue spent 2 h of its 2 h 14 min in five-minute pauses, while Pawchive
 * had only asked for ten seconds.
 */
@Singleton
internal class ServerPauses @Inject constructor() {

    private class State {
        var untilMs = 0L
        var lastAskedMs = Long.MIN_VALUE / 2
        var level = 0
    }

    private val states = java.util.concurrent.ConcurrentHashMap<String, State>()

    /** [server] answered "busy" at [nowMs], asking to wait [retryAfterMs] (null: it did not say). */
    fun asked(server: String, nowMs: Long, retryAfterMs: Long?) {
        val state = states.getOrPut(server) { State() }
        synchronized(state) {
            /** Inside a pause already: the same request. Only lengthened if this answer asks for more. */
            if (nowMs < state.untilMs) {
                retryAfterMs?.let { state.untilMs = maxOf(state.untilMs, nowMs + it.coerceAtMost(MAX_MS)) }
                return
            }
            state.level = if (nowMs - state.lastAskedMs > CALM_MS) 1 else (state.level + 1).coerceAtMost(MAX_LEVEL)
            state.lastAskedMs = nowMs
            val base = (retryAfterMs ?: DEFAULT_MS).coerceAtLeast(MIN_MS)
            state.untilMs = nowMs + (base shl (state.level - 1)).coerceAtMost(MAX_MS)
        }
    }

    /** Until when [server] is to be left alone; 0 when it is not. */
    fun untilMs(server: String): Long = states[server]?.let { synchronized(it) { it.untilMs } } ?: 0L

    companion object {
        const val MIN_MS = 10_000L
        const val DEFAULT_MS = 15_000L
        const val MAX_MS = 120_000L
        private const val MAX_LEVEL = 5

        /** Five minutes without being asked: the next pause starts from the server's own number again. */
        const val CALM_MS = 300_000L
    }
}
