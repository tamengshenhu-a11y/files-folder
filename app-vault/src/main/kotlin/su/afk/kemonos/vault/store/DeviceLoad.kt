package su.afk.kemonos.vault.store

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process

/**
 * Sending, downloading and making small pictures run next to whatever else
 * the phone is doing, a game included. They give way to it:
 *
 * - CPU work (encryption on the sending thread, picture decoding) runs at
 *   background priority, which Android also keeps on the small cores. The
 *   phone's other work goes first; when it is idle the vault still gets all
 *   the time it can use. The network is the limit for sending anyway: the
 *   small cores encrypt far faster than Drive takes the bytes.
 * - When the phone is warm (Android's thermal status, the headroom before
 *   it throttles), pictures are made one at a time ([hot]).
 */
object DeviceLoad {

    /**
     * Runs [block] at background priority on this thread and puts the
     * thread's priority back after. [block] must not suspend: a coroutine
     * could go on on another thread, and this one would stay low.
     */
    inline fun <T> lowPriority(block: () -> T): T {
        val before = lower()
        try {
            return block()
        } finally {
            restore(before)
        }
    }

    /** The thread's priority before, or [KEEP] when it was not changed. */
    fun lower(): Int {
        val before = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull() ?: return KEEP
        if (before >= Process.THREAD_PRIORITY_BACKGROUND) return KEEP
        return if (runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }.isSuccess) before else KEEP
    }

    fun restore(before: Int) {
        if (before != KEEP) runCatching { Process.setThreadPriority(before) }
    }

    const val KEEP = Int.MIN_VALUE

    @Volatile private var hotAt = 0L
    @Volatile private var wasHot = false

    /**
     * Whether the phone is warm enough that Android may soon slow it down:
     * moderate thermal status or worse, or 80 % of the headroom used.
     * Asked of Android at most every [HOT_CHECK_MS] (the headroom answers
     * nothing when asked more often than once a second).
     */
    fun hot(context: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - hotAt < HOT_CHECK_MS) return wasHot
        hotAt = now
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else 0
        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { power.getThermalHeadroom(HEADROOM_SECONDS) }.getOrDefault(Float.NaN)
        } else Float.NaN
        wasHot = isHot(status, headroom)
        return wasHot
    }

    /** [status]: PowerManager.THERMAL_STATUS_*; [headroom]: 1.0 = throttling, NaN = unknown. */
    internal fun isHot(status: Int, headroom: Float): Boolean =
        status >= MODERATE || (!headroom.isNaN() && headroom >= HOT_HEADROOM)

    /** PowerManager.THERMAL_STATUS_MODERATE (API 29), here for the JVM tests. */
    private const val MODERATE = 2
    private const val HOT_HEADROOM = 0.8f
    private const val HEADROOM_SECONDS = 10
    private const val HOT_CHECK_MS = 5_000L

    /**
     * How often the sending notification is redrawn: every second while the
     * app is on the screen, rarer behind another app (each redraw is work for
     * the system's UI, beside a game too).
     */
    fun notificationGapMs(visible: Boolean): Long = if (visible) 1_000L else 3_000L
}
