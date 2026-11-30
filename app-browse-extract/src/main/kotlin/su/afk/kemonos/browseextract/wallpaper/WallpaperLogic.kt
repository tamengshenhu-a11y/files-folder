package su.afk.kemonos.browseextract.wallpaper

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Which picture comes next. Pure, so the order rules are testable. */
object NextPicture {

    /**
     * @param current the picture on screen now; when it left the list, the
     *                order starts again from the first one.
     */
    fun after(images: List<ImageRef>, current: ImageRef?, random: Boolean, rng: Random = Random.Default): ImageRef? {
        if (images.isEmpty()) return null
        if (images.size == 1) return images.first()
        val index = images.indexOf(current)
        if (random) {
            /** Never the same one twice in a row. */
            var pick = rng.nextInt(images.size - 1)
            if (index >= 0 && pick >= index) pick++
            return images[pick]
        }
        return images[(index + 1).mod(images.size)]
    }

    /** The source after [current] among albums then folders, wrapping round. */
    fun sourceAfter(sources: List<WpSource>, current: WpSource?): WpSource? {
        if (sources.isEmpty()) return null
        val index = sources.indexOf(current)
        return sources[(index + 1).mod(sources.size)]
    }
}

/** When a timed change fires next. Pure. */
object ScheduleTimes {

    /** The first moment strictly after [now] the schedule fires, or null when it never will again. */
    fun next(schedule: WpSchedule, now: LocalDateTime): LocalDateTime? {
        if (!schedule.active) return null
        val date = schedule.date
        if (date != null) {
            val day = LocalDate.ofEpochDay(date)
            if (!schedule.yearly) {
                return day.atTime(schedule.hour, schedule.minute).takeIf { it.isAfter(now) }
            }
            for (yearOffset in 0..8) {
                val year = now.year + yearOffset
                /** 29 February moves to 28 February in other years. */
                val candidate = runCatching { day.withYear(year) }.getOrNull() ?: continue
                val at = candidate.atTime(schedule.hour, schedule.minute)
                if (at.isAfter(now)) return at
            }
            return null
        }
        if (schedule.days.isEmpty()) return null
        val until = schedule.until?.let(LocalDate::ofEpochDay)
        for (offset in 0..7) {
            val day = now.toLocalDate().plusDays(offset.toLong())
            if (until != null && day.isAfter(until)) return null
            if (day.dayOfWeek.value !in schedule.days) continue
            val at = day.atTime(schedule.hour, schedule.minute)
            if (at.isAfter(now)) return at
        }
        return null
    }

    fun nextMillis(schedule: WpSchedule, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val now = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMillis), zone)
        return next(schedule, now)?.atZone(zone)?.toInstant()?.toEpochMilli()
    }

    /** "毎日", "平日", "土日", "月・水・金", or a date. */
    fun describe(schedule: WpSchedule): String {
        schedule.date?.let { epochDay ->
            val day = LocalDate.ofEpochDay(epochDay)
            return if (schedule.yearly) "毎年 ${day.monthValue}月${day.dayOfMonth}日" else "${day.year}年${day.monthValue}月${day.dayOfMonth}日"
        }
        val days = schedule.days
        return when {
            days.size == 7 -> "毎日"
            days == setOf(1, 2, 3, 4, 5) -> "平日"
            days == setOf(6, 7) -> "土日"
            days.isEmpty() -> "曜日なし"
            else -> days.sorted().joinToString("・") { DAY_NAMES[it - 1] }
        } + (schedule.until?.let { " （${LocalDate.ofEpochDay(it).let { d -> "${d.monthValue}/${d.dayOfMonth}" }} まで）" } ?: "")
    }

    val DAY_NAMES = listOf("月", "火", "水", "木", "金", "土", "日")

}

/** Crop rectangles that keep the screen's shape. Pure. */
object CropMath {

    /**
     * The largest rectangle of aspect [targetAspect] (width / height) centred
     * in a picture of [imageWidth] x [imageHeight], as fractions.
     */
    fun centred(imageWidth: Int, imageHeight: Int, targetAspect: Float): CropRect {
        if (imageWidth <= 0 || imageHeight <= 0 || targetAspect <= 0f) return CropRect(0f, 0f, 1f, 1f)
        val imageAspect = imageWidth.toFloat() / imageHeight
        return if (imageAspect > targetAspect) {
            val w = targetAspect / imageAspect
            CropRect((1 - w) / 2, 0f, (1 + w) / 2, 1f)
        } else {
            val h = imageAspect / targetAspect
            CropRect(0f, (1 - h) / 2, 1f, (1 + h) / 2)
        }
    }

    /**
     * Moves and scales [rect] by a gesture, keeping its shape and keeping it
     * inside the picture. [scale] > 1 makes it larger.
     */
    fun moveAndScale(rect: CropRect, dx: Float, dy: Float, scale: Float, imageWidth: Int, imageHeight: Int): CropRect {
        val maxRect = centred(imageWidth, imageHeight, rect.width * imageWidth / (rect.height * imageHeight))
        /** Smallest crop: a tenth of the largest one. */
        val factor = (rect.width * scale / maxRect.width).coerceIn(0.1f, 1f) * maxRect.width / rect.width
        val w = rect.width * factor
        val h = rect.height * factor
        val cx = (rect.left + rect.right) / 2 + dx
        val cy = (rect.top + rect.bottom) / 2 + dy
        val left = min(max(cx - w / 2, 0f), 1f - w)
        val top = min(max(cy - h / 2, 0f), 1f - h)
        return CropRect(left, top, left + w, top + h)
    }
}
