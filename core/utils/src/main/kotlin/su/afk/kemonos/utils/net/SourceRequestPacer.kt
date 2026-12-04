package su.afk.kemonos.utils.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Общая на всё приложение задержка между запросами к файлам.
 *
 * Один на процесс: ограничение считается по серверу источника, а не по воркеру,
 * и десяток воркеров, каждый со своим счётчиком, вместе выдавали бы десяток
 * запросов в секунду.
 *
 * Лежит в общем модуле, а не в фиче переноса, потому что просьба держателя
 * серверов относится к приложению целиком. Пока пейсер был внутри PikPak,
 * второй путь загрузки — через системный загрузчик — шёл мимо него вовсе.
 *
 * Объект, а не внедряемая зависимость: счёт идёт по одному серверу на весь
 * процесс, и второго экземпляра быть не должно ни при каких настройках графа.
 */
object SourceRequestPacer {

    private val lock = Mutex()
    private var lastRequestAtMs = 0L

    /**
     * The gap now: [SourcePolitePolicy.MIN_REQUEST_INTERVAL_MS] at least,
     * wider while the server keeps answering "busy" ([AdaptiveGap]).
     */
    val gap = AdaptiveGap(SourcePolitePolicy.MIN_REQUEST_INTERVAL_MS)

    /** Ждёт, пока с прошлого запроса пройдёт положенный промежуток. */
    suspend fun awaitTurn() {
        val waitMs = lock.withLock {
            val now = System.currentTimeMillis()
            val earliest = lastRequestAtMs + gap.currentMs()

            /** Место в очереди занимается сразу: иначе ждущие стартуют разом. */
            lastRequestAtMs = maxOf(now, earliest)
            (earliest - now).coerceAtLeast(0L)
        }

        if (waitMs > 0) delay(waitMs)
    }
}

/**
 * The gap between requests, found by the server's answers: each "busy"
 * (429, 503) makes it half as long again, up to [maxMs]; each run of
 * [calmAfter] requests that went through takes a fifth off, back towards
 * [baseMs] (from the top to the base in about 35 files).
 *
 * Pawchive answers a file through a redirect: one file is two requests, and
 * on 2026-12-01 it answered "429" after five to seven files at one every
 * 1.3 s, on two phones. A fixed gap meant a pause after every handful of
 * files; this one settles where the server stops asking.
 *
 * After a "busy" the gap stays at least where that answer put it for
 * [holdMs]. Without this, a calm run took it back to the base within a
 * minute and the server said "busy" again: on 2026-12-05 that made seven
 * two-minute pauses in fifteen minutes (about six files a minute, against
 * thirty once it settled).
 */
class AdaptiveGap(
    private val baseMs: Long,
    private val maxMs: Long = 6_000L,
    private val calmAfter: Int = 5,
    private val holdMs: Long = HOLD_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    @Volatile private var gapMs = baseMs
    private var calm = 0
    private var floorMs = baseMs
    private var floorUntilMs = Long.MIN_VALUE

    fun currentMs(): Long = gapMs

    @Synchronized
    fun busy() {
        calm = 0
        gapMs = minOf(maxMs, gapMs * 3 / 2)
        floorMs = gapMs
        floorUntilMs = clockMs() + holdMs
    }

    @Synchronized
    fun went() {
        val floor = if (clockMs() < floorUntilMs) floorMs else baseMs
        if (gapMs <= floor) return
        if (++calm >= calmAfter) {
            calm = 0
            gapMs = maxOf(floor, gapMs * 4 / 5)
        }
    }

    companion object {
        /** How long a "busy" keeps the gap from narrowing again. */
        const val HOLD_MS = 10 * 60_000L
    }
}
