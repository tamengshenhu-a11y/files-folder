package su.afk.kemonos.download.util

import android.app.DownloadManager

/**
 * Одна незаконченная или неудачная загрузка у системного загрузчика — то,
 * что нужно, чтобы решить, можно ли отдать ему следующую.
 *
 * @param lastModifiedMs когда загрузчик последний раз трогал строку
 * (COLUMN_LAST_MODIFIED_TIMESTAMP): у ждущей старта — время постановки.
 */
internal data class LoaderRow(
    val id: Long,
    val status: Int,
    val reason: Int,
    val lastModifiedMs: Long,
)

/**
 * @param occupying сколько мест из пяти занято.
 * @param outstanding сколько всего отдано и ещё не кончилось.
 * @param deferred сколько загрузчик придерживает: поставлены, но не начаты
 * дольше обычного.
 */
internal data class SlotUsage(val running: Int, val occupying: Int, val outstanding: Int, val deferred: Int = 0)

/**
 * Сколько мест занято у загрузчика.
 *
 * Просьба держателя файловых серверов — не больше пяти одновременных
 * загрузок. Загрузчик сам не ограничивает ни число, ни частоту, поэтому место
 * занимает всё, что он вот-вот начнёт качать:
 * - качающаяся;
 * - ждущая старта. Обычно загрузчик берёт её за доли секунды; если дольше
 *   [deferredMs] — он её придерживает (система не даёт ему работать: квота
 *   заданий, сон устройства), и новые ему не отдаются, пока не начнёт: на
 *   эмуляторе он придержал семнадцать и, когда отпустило, запустил разом по
 *   шесть с лишним за секунду. Ждущая дольше [stalePendingMs] считается
 *   брошенной и места не держит: иначе такая очередь стояла бы вечно;
 * - на паузе: ждёт сети, Wi‑Fi или повтора после ошибки сервера. Загрузчик
 *   возобновляет такие сам и разом — без счёта их было бы не удержать: на
 *   эмуляторе после сбоя сервера пятнадцать отложенных ушли залпом по восемь
 *   одновременно. Пауза по неизвестной причине, не менявшаяся дольше
 *   [stalePausedMs], места не держит — по той же причине, что и брошенное
 *   ожидание.
 */
internal fun slotUsage(
    rows: List<LoaderRow>,
    nowMs: Long,
    deferredMs: Long = DEFERRED_MS,
    stalePendingMs: Long = STALE_PENDING_MS,
    stalePausedMs: Long = STALE_PAUSED_MS,
): SlotUsage {
    var running = 0
    var occupying = 0
    var outstanding = 0
    var deferred = 0
    rows.forEach { row ->
        when (row.status) {
            DownloadManager.STATUS_RUNNING -> {
                running++
                occupying++
                outstanding++
            }
            DownloadManager.STATUS_PENDING -> {
                outstanding++
                val age = nowMs - row.lastModifiedMs
                if (age < stalePendingMs) {
                    occupying++
                    if (age >= deferredMs) deferred++
                }
            }
            DownloadManager.STATUS_PAUSED -> {
                outstanding++
                val known = row.reason == DownloadManager.PAUSED_WAITING_TO_RETRY ||
                    row.reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK ||
                    row.reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI
                if (known || nowMs - row.lastModifiedMs < stalePausedMs) occupying++
            }
        }
    }
    return SlotUsage(running = running, occupying = occupying, outstanding = outstanding, deferred = deferred)
}

/** Место есть: меньше пяти занято и загрузчик ничего не придерживает ([slotUsage]). */
internal fun hasDownloadRoom(
    occupying: Int,
    outstanding: Int,
    cap: Int,
    maxOutstanding: Int,
    deferred: Int = 0,
): Boolean = deferred == 0 && occupying < cap && outstanding < maxOutstanding

/**
 * Сервер просит сбавить: новые, недавние ответы, а не всё, что лежит в списке.
 *
 * Прежде хватало одной старой неудачи с 429 или 503 где-нибудь в списке
 * загрузок: каждый следующий файл ждал полминуты, и так до тех пор, пока её
 * не удалят руками. На эмуляторе шесть файлов шли две с половиной минуты, по
 * одному.
 *
 * В счёт идут ответы последних [recentMs]:
 * - 429 и 503 (загрузчик уже бросил повторять) — каждый;
 * - пауза перед повтором — загрузчику ответили 503 или 5xx и он ждёт, — каждая;
 * - 403 — только несколько подряд ([forbiddenBurst] за [recentMs]): так
 *   файловые серверы Pawchive отвечают тем, кто спешит, а одиночный 403 —
 *   обычно просто недоступный файл.
 *
 * @param seen уже учтённые строки: каждая просит паузу один раз.
 * @return строки, которые надо считать учтёнными, и просьба ли это о паузе.
 */
internal fun slowDownSignals(
    rows: List<LoaderRow>,
    seen: Set<Long>,
    nowMs: Long,
    recentMs: Long = RECENT_SIGNAL_MS,
    forbiddenBurst: Int = FORBIDDEN_BURST,
): SlowDown {
    val recent = rows.filter { it.id !in seen && nowMs - it.lastModifiedMs in 0..recentMs }
    val asked = recent.filter { row ->
        (row.status == DownloadManager.STATUS_FAILED && (row.reason == 429 || row.reason == 503)) ||
            (row.status == DownloadManager.STATUS_PAUSED && row.reason == DownloadManager.PAUSED_WAITING_TO_RETRY)
    }
    val forbidden = recent.filter { it.status == DownloadManager.STATUS_FAILED && it.reason == 403 }
    val burst = forbidden.size >= forbiddenBurst
    val asking = asked + if (burst) forbidden else emptyList()
    return SlowDown(
        slowDown = asking.isNotEmpty(),
        consumed = asking.mapTo(HashSet()) { it.id },
        latestMs = asking.maxOfOrNull { it.lastModifiedMs } ?: 0L,
    )
}

/** @param latestMs когда пришёл последний из этих ответов. */
internal data class SlowDown(val slowDown: Boolean, val consumed: Set<Long>, val latestMs: Long = 0L)

/**
 * Пауза, о которой попросил сервер.
 *
 * Каждая новая просьба удваивает паузу: 30 с, минута, две, четыре, дальше
 * пять минут. Десять минут без просьб — снова с 30 с. Так поступают и другие
 * загрузчики Pawchive; потолок в пять минут — у них же.
 */
internal class ServerCooldown(
    private val baseMs: Long = 30_000L,
    private val maxMs: Long = 300_000L,
    private val calmMs: Long = 600_000L,
    private val sameEpisodeMs: Long = SAME_EPISODE_MS,
) {
    private var level = 0
    private var lastAskedAtMs = Long.MIN_VALUE / 2
    var untilMs: Long = 0L
        private set

    /**
     * Сервер попросил сбавить.
     *
     * @param answeredAtMs когда пришёл ответ. Ответы на запросы, которые уже
     * были в пути, когда мы сбавили, — тот же случай, а не новая просьба: на
     * эмуляторе два файла, получившие 503 почти разом, растянули паузу до двух
     * минут вместо одной.
     * @return продлена ли пауза.
     */
    fun asked(nowMs: Long, answeredAtMs: Long = nowMs): Boolean {
        if (answeredAtMs <= lastAskedAtMs + sameEpisodeMs) return false
        level = if (nowMs - lastAskedAtMs > calmMs) 1 else level + 1
        lastAskedAtMs = nowMs
        val pause = (baseMs shl (level - 1).coerceAtMost(MAX_SHIFT)).coerceAtMost(maxMs)
        untilMs = maxOf(untilMs, nowMs + pause)
        return true
    }

    private companion object {
        const val MAX_SHIFT = 8
    }
}

internal const val DEFERRED_MS = 3_000L
internal const val STALE_PENDING_MS = 30 * 60_000L
internal const val STALE_PAUSED_MS = 30 * 60_000L
internal const val RECENT_SIGNAL_MS = 120_000L
internal const val FORBIDDEN_BURST = 3

/** Ответы, пришедшие в эти секунды после решения сбавить, — тот же случай: запросы уже были в пути. */
internal const val SAME_EPISODE_MS = 10_000L
