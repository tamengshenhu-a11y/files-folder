package su.afk.kemonos.browseextract.files

import kotlinx.serialization.Serializable

enum class ViewMode { LIST, GRID }

/**
 * @param path folder path under the download root, "/"-joined; "" is the root.
 * @param recursive also applies to every folder below [path] that has no rule of its own.
 */
@Serializable
data class ViewRule(val path: String, val mode: ViewMode, val recursive: Boolean)

/**
 * List or tiles, remembered folder by folder.
 *
 * A folder's own choice wins. Without one, the nearest folder above it that
 * was set "for everything below" decides. Without that, it is a list.
 */
data class ViewModes(val rules: Map<String, ViewRule> = emptyMap()) {

    fun modeFor(path: List<String>): ViewMode {
        val key = key(path)
        rules[key]?.let { return it.mode }
        for (depth in path.size - 1 downTo 0) {
            val rule = rules[key(path.take(depth))] ?: continue
            if (rule.recursive) return rule.mode
        }
        return ViewMode.LIST
    }

    /** Only this folder; folders below keep following whatever they followed. */
    fun setHere(path: List<String>, mode: ViewMode): ViewModes {
        val key = key(path)
        return copy(rules = rules + (key to ViewRule(key, mode, recursive = false)))
    }

    /**
     * This folder and everything below it. Choices made earlier for folders
     * below are dropped, otherwise they would keep overriding this one.
     */
    fun setBelow(path: List<String>, mode: ViewMode): ViewModes {
        val key = key(path)
        val kept = rules.filterKeys { !isBelow(it, key) }
        return copy(rules = kept + (key to ViewRule(key, mode, recursive = true)))
    }

    /** Whether this folder's mode comes from a "for everything below" rule set on it. */
    fun appliesBelow(path: List<String>): Boolean = rules[key(path)]?.recursive == true

    companion object {
        fun key(path: List<String>): String = path.joinToString("/")

        private fun isBelow(candidate: String, ancestor: String): Boolean =
            if (ancestor.isEmpty()) candidate.isNotEmpty() else candidate.startsWith("$ancestor/")
    }
}
