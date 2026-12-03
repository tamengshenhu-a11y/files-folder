package su.afk.kemonos.browseextract.wallpaper

import kotlinx.serialization.Serializable

/**
 * One picture, GIF or video: an absolute file path ("/storage/emulated/0/…")
 * or a content:// address kept from the system file picker.
 */
typealias ImageRef = String

/** How the wallpaper shows a file: drawn once, drawn frame by frame, or played. */
enum class WpMediaKind { STILL, ANIMATED, VIDEO }

/** A hand-picked set of pictures, in the order they were added. */
@Serializable
data class WpAlbum(val id: String, val name: String, val images: List<ImageRef> = emptyList())

/**
 * A folder whose files are read again every time it is used.
 *
 * @param recursive its subfolders too, as one flat list: a creator's folder
 * with a folder per post.
 */
@Serializable
data class WpFolder(val path: String, val recursive: Boolean = false)

/** What the wallpaper is taking pictures from. */
@Serializable
sealed interface WpSource {
    @Serializable
    data class Album(val id: String) : WpSource

    @Serializable
    data class Folder(val path: String) : WpSource
}

/** Fixed: the screen's own size. Scrollable: as wide as it is tall, moving with the home pages. */
@Serializable
enum class WpSize { FIXED, SCROLLABLE }

@Serializable
enum class WpScale { FILL, FIT }

/** Part of a picture to use, as fractions of its width and height (0..1). */
@Serializable
data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

@Serializable
enum class IntervalUnit(val millis: Long) { SECONDS(1_000), MINUTES(60_000), HOURS(3_600_000), DAYS(86_400_000) }

@Serializable
data class WpInterval(val enabled: Boolean = false, val amount: Int = 15, val unit: IntervalUnit = IntervalUnit.MINUTES) {
    /** Never below 10 seconds: a wallpaper that changes faster only drains the battery. */
    val millis: Long get() = (amount.coerceAtLeast(1) * unit.millis).coerceAtLeast(10_000)
}

/** What a timed change does. */
@Serializable
sealed interface WpAction {
    @Serializable
    data object Next : WpAction

    @Serializable
    data class SwitchTo(val source: WpSource) : WpAction
}

/**
 * A change at a set time.
 *
 * Repeats on [days] (1 = Monday … 7 = Sunday) unless [date] is set; then it
 * fires on that date only, or on that day every year with [yearly].
 * [until] (epoch day) ends a weekly repeat.
 */
@Serializable
data class WpSchedule(
    val id: String,
    val hour: Int,
    val minute: Int,
    val active: Boolean = true,
    val action: WpAction = WpAction.Next,
    val days: Set<Int> = (1..7).toSet(),
    val date: Long? = null,
    val yearly: Boolean = false,
    val until: Long? = null,
)

@Serializable
data class WpSettings(
    /** 0 = as is, 100 = black. */
    val dim: Int = 0,
    val changeOnHomeShown: Boolean = false,
    val changeOnHomeHidden: Boolean = false,
    val changeOnUnlock: Boolean = true,
    val random: Boolean = false,
    val size: WpSize = WpSize.FIXED,
    val scale: WpScale = WpScale.FILL,
    val blurBehindFit: Boolean = false,
    /** Double tap on an empty part of the home screen: next picture. */
    val doubleTapNext: Boolean = true,
    /** Triple tap: next album or folder. */
    val tripleTapNextSource: Boolean = true,
)

/** Everything the wallpaper keeps, saved as one file. */
@Serializable
data class WpData(
    val albums: List<WpAlbum> = emptyList(),
    val folders: List<WpFolder> = emptyList(),
    /** Picture -> size mode -> part of it to use. */
    val crops: Map<ImageRef, Map<WpSize, CropRect>> = emptyMap(),
    val active: WpSource? = null,
    val current: ImageRef? = null,
    val interval: WpInterval = WpInterval(),
    val schedules: List<WpSchedule> = emptyList(),
    val settings: WpSettings = WpSettings(),
)
