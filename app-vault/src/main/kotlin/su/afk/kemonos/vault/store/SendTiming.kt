package su.afk.kemonos.vault.store

import kotlinx.coroutines.sync.Mutex

/**
 * Whether a kick asks WorkManager for a worker; kept apart from Android for
 * the tests.
 *
 * Before 0.1.8 a kick asked once and then waited for that worker to start:
 * when Android never started it (stopped, held back by a quota), every later
 * kick was lost until the app was restarted, and the sending stopped for
 * good. Now a request that has not started within [staleMs] is asked for
 * again, replacing the old one, so it runs at once.
 *
 * While a worker runs, a kick asks for nothing: the running pass takes the
 * new files, and the last worker to end asks again when some came at its
 * very end ([VaultUploader.workerEnded]). (0.1.8 put one more request behind
 * the running worker every minute, hundreds after hours of sending, and
 * while a scheduled run sent, each new file started a worker that found the
 * sending busy.)
 */
internal class KickGate(private val staleMs: Long = 60_000L) {
    enum class Ask { NONE, NEW }

    /** When a worker was asked for that has not started yet (null: none). */
    private var queuedAt: Long? = null

    /** [workers]: workers running now; [force]: the person asked, or the app came on the screen. */
    @Synchronized
    fun ask(now: Long, force: Boolean, workers: Int): Ask {
        if (workers > 0) return Ask.NONE
        val asked = queuedAt
        if (!force && asked != null && now - asked < staleMs) return Ask.NONE
        queuedAt = now
        return Ask.NEW
    }

    /** A worker started: the next kick after it ends asks for one again. */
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

    /**
     * After a pass: whether another starts at once, for files that came
     * while it ended. Never when only the person can go on (the vault is
     * not open, Google wants a sign-in): in 0.1.8 a pass that found the vault
     * locked left the request standing and started again at once, without
     * end, using a whole core. Nor when it ended to hand over to the
     * transfer job.
     */
    fun passAgain(done: Boolean, needsPerson: Boolean, handedOver: Boolean, pending: Boolean): Boolean =
        done && !needsPerson && !handedOver && pending
}

/**
 * Whether a worker may run as a foreground service; kept apart from
 * Android for the tests ([ForegroundPermit] asks Android for the facts).
 *
 * From Android 12 an app that is not on the screen may not start one, unless
 * the person set its battery use to unrestricted, and from Android 15 a data
 * sync one runs 6 hours a day in all, until the app is opened again. A worker
 * that asks all the same is refused, and WorkManager then keeps it as a
 * foreground worker without the service: Android's stops no longer reach it,
 * and it is frozen with the app while it holds the sending. A worker that
 * does not ask runs as a plain job: Android stops it after some minutes and
 * WorkManager starts it again, so it goes on by itself.
 */
internal object ForegroundRule {
    /** Android 12 (API 31): no foreground service started from the background. */
    const val BACKGROUND_LIMIT_SDK = 31

    /** A refusal holds this long at most: the data sync hours are counted over a day. */
    const val REFUSAL_KEEP_MS = 24 * 60 * 60_000L

    /** Refused moments ago: not asked again before this, even on the screen (no worker after worker refused). */
    const val RETRY_GAP_MS = 60_000L

    /**
     * [visible]: an activity of the app is on the screen; [unrestricted]:
     * the person set the battery use to unrestricted (exempt from battery
     * optimisations); [refusedAt]: when Android last refused or stopped one
     * for its time limit (0: never), until the app is opened again.
     */
    fun mayStart(sdk: Int, visible: Boolean, unrestricted: Boolean, refusedAt: Long, now: Long): Boolean = when {
        refusedAt > 0 && now - refusedAt < RETRY_GAP_MS -> false
        /** On the screen Android allows it, and Android 15 gives its hours back (opening the app clears [refusedAt]). */
        visible -> true
        refusedAt > 0 && now - refusedAt < REFUSAL_KEEP_MS -> false
        sdk < BACKGROUND_LIMIT_SDK -> true
        else -> unrestricted
    }
}

/**
 * Waits for [this] lock with [waiting] on only while it waits: off when it has
 * the lock and also when the wait is cancelled. The transfer job waits so for
 * a worker's pass, which stops starting files meanwhile; in 0.1.8 a job
 * stopped while it waited left the flag on, and from then on every worker
 * stopped at once for a job that was gone, until the app was restarted.
 */
internal suspend fun Mutex.lockWhile(waiting: (Boolean) -> Unit) {
    waiting(true)
    try {
        lock()
    } finally {
        waiting(false)
    }
}
