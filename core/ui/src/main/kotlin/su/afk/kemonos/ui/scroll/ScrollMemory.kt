package su.afk.kemonos.ui.scroll

import android.content.SharedPreferences

/** Where a list was scrolled to: the first item on screen and how far into it. */
data class ScrollSpot(val index: Int, val offset: Int)

/** Key-value text, kept on disk in the app; a map in tests. */
interface SpotStore {
    fun all(): Map<String, String>
    fun put(key: String, value: String)
    fun remove(keys: Collection<String>)
}

class PrefsSpotStore(private val prefs: SharedPreferences) : SpotStore {
    override fun all(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(keys: Collection<String>) {
        prefs.edit().apply { keys.forEach(::remove) }.apply()
    }
}

/**
 * Scroll positions of every list in the app, kept across launches: each
 * folder's list (and tiles), and the strip of files under each folder.
 * Coming back to a folder — up from a subfolder, or days later — shows it
 * where it was left.
 *
 * At most [LIMIT] places are kept; the ones not looked at for longest go first.
 */
class ScrollMemory(private val store: SpotStore, private val clock: () -> Long = System::currentTimeMillis) {
    private val spots = HashMap<String, Pair<ScrollSpot, Long>>()

    init {
        store.all().forEach { (key, value) -> parse(value)?.let { spots[key] = it } }
    }

    @Synchronized
    fun get(key: String): ScrollSpot? = spots[key]?.first

    @Synchronized
    fun put(key: String, spot: ScrollSpot) {
        val before = spots[key]?.first
        if (before == spot) return
        /** The top of a list is where it opens anyway: nothing to keep. */
        if (spot.index == 0 && spot.offset == 0) {
            if (spots.remove(key) != null) store.remove(listOf(key))
            return
        }
        val now = clock()
        spots[key] = spot to now
        store.put(key, "${spot.index},${spot.offset},$now")
        if (spots.size > LIMIT) {
            val oldest = spots.entries.sortedBy { it.value.second }.take(spots.size - LIMIT + TRIM).map { it.key }
            oldest.forEach(spots::remove)
            store.remove(oldest)
        }
    }

    private fun parse(value: String): Pair<ScrollSpot, Long>? {
        val parts = value.split(',')
        val index = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val offset = parts.getOrNull(1)?.toIntOrNull() ?: return null
        val time = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        return ScrollSpot(index, offset) to time
    }

    companion object {
        const val LIMIT = 800
        private const val TRIM = 100

        /** One key per folder and way of showing it; strips have their own. */
        fun folderKey(rootPath: String, path: List<String>, grid: Boolean): String =
            "${if (grid) "g" else "l"}|$rootPath|${path.joinToString("/")}"

        fun stripKey(folderPath: String): String = "s|$folderPath"
    }
}
