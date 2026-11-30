package su.afk.kemonos.browseextract.wallpaper

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides which picture the wallpaper shows and when it changes.
 *
 * The wallpaper service only draws [WallpaperStore.data]'s `current`. Changes
 * come from here: the interval timer (while the wallpaper is in use), timed
 * changes (alarms), unlocking, home shown/hidden and taps.
 */
@Singleton
class WallpaperController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val store: WallpaperStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ticker: Job? = null
    private var engines = 0

    /** Next picture of the active album or folder. */
    fun next() {
        val data = store.data.value
        val pictures = WallpaperStore.picturesOf(data, data.active)
        val next = NextPicture.after(pictures, data.current, data.settings.random) ?: return
        store.update { it.copy(current = next) }
    }

    /** Pictures found unreadable since the last one that drew: each skipped once, so a folder of broken files does not spin. */
    private val unreadable = HashSet<ImageRef>()

    /**
     * The picture on screen could not be decoded (broken, still downloading,
     * or its permission is gone): moves on to the next readable one rather
     * than leaving the screen black. Stays put once every picture failed.
     */
    @Synchronized
    fun skipUnreadable(ref: ImageRef) {
        val data = store.data.value
        if (data.current != ref) return
        unreadable += ref
        val pictures = WallpaperStore.picturesOf(data, data.active).filter { it == ref || it !in unreadable }
        val next = NextPicture.after(pictures, ref, data.settings.random) ?: return
        if (next == ref) return
        store.update { if (it.current == ref) it.copy(current = next) else it }
    }

    /** A picture drew: the next broken one gets skipped again. */
    @Synchronized
    fun markReadable() {
        unreadable.clear()
    }

    /** Next album or folder, from its first picture (or a random one). */
    fun nextSource() {
        val data = store.data.value
        val source = NextPicture.sourceAfter(WallpaperStore.allSources(data), data.active) ?: return
        switchTo(source)
    }

    fun switchTo(source: WpSource, startAt: ImageRef? = null) {
        val data = store.data.value
        val pictures = WallpaperStore.picturesOf(data, source)
        val first = startAt?.takeIf { it in pictures }
            ?: if (data.settings.random) NextPicture.after(pictures, null, true) else pictures.firstOrNull()
        store.update { it.copy(active = source, current = first) }
    }

    /** Whether this app's live wallpaper is the one in use. */
    fun isOurWallpaperActive(): Boolean =
        WallpaperManager.getInstance(context).wallpaperInfo?.packageName == context.packageName

    /** The system screen that sets this app's live wallpaper (the person confirms there). */
    fun chooserIntent(): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(context, AutoWallpaperService::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // ---- interval timer, alive while a wallpaper engine is ---------------------------------

    /**
     * Changes caused by events rather than by the person: unlocking, the home
     * screen showing or hiding, the interval. One unlock also shows the home
     * screen, and home and lock screen may each run an engine, so events
     * arriving together count once.
     */
    fun nextFromEvent() {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (now - lastEventChange < EVENT_GAP_MS) return
            lastEventChange = now
        }
        next()
    }

    @Volatile private var lastEventChange = 0L

    /**
     * Unlocking is announced by SystemUI, which is another app: a receiver
     * registered as not exported never hears it. USER_PRESENT is a protected
     * broadcast — only the system side can send it — so listening openly is safe.
     */
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (store.data.value.settings.changeOnUnlock) nextFromEvent()
        }
    }

    /** One timer and one unlock receiver for the whole app, however many engines run. */
    @Synchronized
    fun engineStarted() {
        engines++
        if (engines > 1) return
        ContextCompat.registerReceiver(context, unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED)
        ticker = scope.launch {
            /**
             * collectLatest: a new interval (or turning it off) cancels the
             * running wait. With plain collect the endless loop below kept the
             * first value forever and ignored every later change.
             */
            store.data.map { it.interval }.distinctUntilChanged().collectLatest { interval ->
                if (!interval.enabled) return@collectLatest
                while (isActive) {
                    delay(interval.millis)
                    nextFromEvent()
                }
            }
        }
    }

    @Synchronized
    fun engineStopped() {
        engines = (engines - 1).coerceAtLeast(0)
        if (engines == 0) {
            runCatching { context.unregisterReceiver(unlockReceiver) }
            ticker?.cancel()
            ticker = null
        }
    }

    // ---- timed changes ---------------------------------------------------------------------

    /** Sets one alarm for the soonest timed change. Call after any schedule edit, and at boot. */
    fun rescheduleAlarms() {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = alarmIntent()
        manager.cancel(pending)
        val now = System.currentTimeMillis()
        val soonest = store.data.value.schedules
            .mapNotNull { schedule -> ScheduleTimes.nextMillis(schedule, now)?.let { it to schedule.id } }
            .minByOrNull { it.first } ?: return
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        if (canExact) {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, soonest.first, pending)
        } else {
            /** Without the exact-alarm permission: within a minute of the time. */
            manager.setWindow(AlarmManager.RTC_WAKEUP, soonest.first, 60_000, pending)
        }
    }

    fun canScheduleExact(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
    }

    /** Runs the timed changes due now (a minute's slack either way), then sets the next alarm. */
    fun runDueSchedules() {
        val now = System.currentTimeMillis()
        store.data.value.schedules
            .filter { it.active }
            .filter { schedule ->
                /** Due if its next time, counted from a minute ago, is no later than a minute ahead. */
                val at = ScheduleTimes.nextMillis(schedule, now - 60_000) ?: return@filter false
                at <= now + 60_000
            }
            .forEach { schedule ->
                when (val action = schedule.action) {
                    WpAction.Next -> next()
                    is WpAction.SwitchTo -> switchTo(action.source)
                }
                /** A one-off date that has passed turns itself off. */
                if (schedule.date != null && !schedule.yearly) {
                    store.upsertSchedule(schedule.copy(active = false))
                }
            }
        rescheduleAlarms()
    }

    private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        ALARM_REQUEST,
        Intent(context, WallpaperAlarmReceiver::class.java).setAction(ACTION_SCHEDULE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val ACTION_SCHEDULE = "su.afk.kemonos.browseextract.WALLPAPER_SCHEDULE"
        private const val EVENT_GAP_MS = 1_500L
        private const val ALARM_REQUEST = 7301

        fun from(context: Context): WallpaperController =
            EntryPointAccessors.fromApplication(context.applicationContext, WallpaperEntryPoint::class.java).controller()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WallpaperEntryPoint {
    fun controller(): WallpaperController
}

/** Timed changes fire here; after a reboot the alarm is set again. */
class WallpaperAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val controller = WallpaperController.from(context)
        /** Off the main thread, and the process is kept until the change is saved. */
        val pending = goAsync()
        Thread {
            try {
                handle(controller, intent)
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun handle(controller: WallpaperController, intent: Intent) {
        when (intent.action) {
            WallpaperController.ACTION_SCHEDULE -> controller.runDueSchedules()
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, "android.intent.action.TIME_SET",
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> controller.rescheduleAlarms()
        }
    }
}
