package su.afk.kemonos.vault.store

/**
 * Whether a kick asks WorkManager for a worker, and how; kept apart from
 * Android for the tests.
 *
 * Before 0.1.8 a kick asked once and then waited for that worker to start:
 * when Android never started it (stopped, held back by a quota), every later
 * kick was lost until the app was restarted, and the sending stopped for
 * good. Now a request that has not started within [staleMs] is asked for
 * again, and when no worker runs the new request replaces the old one, so
 * it runs at once.
 */
internal class KickGate(private val staleMs: Long = 60_000L) {
    enum class Ask { NONE, REPLACE, APPEND }

    /** When a worker was asked for that has not started yet (null: none). */
    private var queuedAt: Long? = null

    /** [workers]: workers running now; [force]: the person asked, or the app came on the screen. */
    @Synchronized
    fun ask(now: Long, force: Boolean, workers: Int): Ask {
        val asked = queuedAt
        if (!force && asked != null && now - asked < staleMs) return Ask.NONE
        queuedAt = now
        return if (workers == 0) Ask.REPLACE else Ask.APPEND
    }

    /** A worker started: the next kick asks for one again. */
    @Synchronized
    fun started() {
        queuedAt = null
    }
}

/** How long the sending waits before going on by itself. */
internal object SendTiming {
    /** First wait after a cut-off pass (network, Drive busy); it doubles up to [SOON_MAX_MS]. */
    const val SOON_BASE_MS = 60_000L
    const val SOON_MAX_MS = 10 * 60_000L

    /** The wait after [streak] cut-off passes in a row: 1, 2, 4, 8, then 10 minutes, never WorkManager's hours. */
    fun soon(streak: Int): Long = (SOON_BASE_MS shl streak.coerceIn(0, 4)).coerceAtMost(SOON_MAX_MS)
}
