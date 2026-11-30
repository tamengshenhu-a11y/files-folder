package su.afk.kemonos.browseextract.files

/** One row of a folder listing. Plain data, so sorting is testable off-device. */
data class Entry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    /** Bytes. For a folder this is -1 until its total has been counted. */
    val size: Long,
    /** Last-modified time in ms: the moment the download or extraction wrote it. */
    val modified: Long,
    /** Items directly inside a folder; -1 for files. */
    val childCount: Int = -1,
) {
    val extension: String = if (isDirectory) "" else extensionOf(name)
    val family: FormatFamily? = if (isDirectory) null else FormatFamily.of(extension)
}

enum class SortKey { NAME, ADDED, SIZE, FORMAT }

data class SortOrder(val key: SortKey = SortKey.NAME, val ascending: Boolean = true)

/**
 * @param extensions formats to keep; empty keeps every format.
 * @param query part of the name, case-insensitive; blank keeps every name.
 */
data class ListFilter(
    val extensions: Set<String> = emptySet(),
    val query: String = "",
) {
    val isActive: Boolean get() = extensions.isNotEmpty() || query.isNotBlank()
}

object Listing {

    /**
     * Folders always come first, whatever the order: they are the way further
     * in, and mixing them into a size or date order hides them among files.
     *
     * The format filter leaves folders alone for the same reason. The name
     * filter does apply to them: typing part of a creator's name should find
     * the creator's folder.
     */
    fun arrange(entries: List<Entry>, order: SortOrder, filter: ListFilter): List<Entry> {
        val query = filter.query.trim()
        val kept = entries.filter { entry ->
            val nameOk = query.isEmpty() || entry.name.contains(query, ignoreCase = true)
            val formatOk = entry.isDirectory || filter.extensions.isEmpty() || entry.extension in filter.extensions
            nameOk && formatOk
        }
        val (folders, files) = kept.partition { it.isDirectory }
        return sortGroup(folders, order) + sortGroup(files, order)
    }

    /** Extensions present among the files, most common first, for the filter chips. */
    fun extensionsIn(entries: List<Entry>): List<Pair<String, Int>> =
        entries.asSequence()
            .filter { !it.isDirectory }
            .groupingBy { it.extension.ifEmpty { NO_EXTENSION } }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }

    const val NO_EXTENSION = ""

    private fun sortGroup(group: List<Entry>, order: SortOrder): List<Entry> {
        val byName = Comparator<Entry> { a, b -> NaturalOrder.compare(a.name, b.name) }
        val primary: Comparator<Entry> = when (order.key) {
            SortKey.NAME -> byName
            SortKey.ADDED -> compareBy<Entry> { it.modified }.then(byName)
            SortKey.SIZE -> compareBy<Entry> { it.size }.then(byName)
            SortKey.FORMAT -> compareBy<Entry> { it.extension }.then(byName)
        }
        /**
         * Unknown folder sizes (-1) stay at the end in both directions, so the
         * order does not jump around while the totals are still being counted.
         */
        val (unknown, known) = if (order.key == SortKey.SIZE) group.partition { it.size < 0 } else emptyList<Entry>() to group
        val sorted = known.sortedWith(primary)
        return (if (order.ascending) sorted else sorted.asReversed()) + unknown.sortedWith(byName)
    }
}

/**
 * Name order that reads numbers as numbers: "2" before "10".
 *
 * Downloads are named "0012_20260824_title_01.zip", where padding already
 * keeps the order, but names inside archives often are "1.png … 10.png".
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val startA = i
                val startB = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val numA = a.substring(startA, i).trimStart('0')
                val numB = b.substring(startB, j).trimStart('0')
                if (numA.length != numB.length) return numA.length - numB.length
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                /** Same value: fewer leading zeros first, so the order is total. */
                val padding = (i - startA) - (j - startB)
                if (padding != 0) return padding
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        if (rest != 0) return rest
        return a.compareTo(b)
    }
}
