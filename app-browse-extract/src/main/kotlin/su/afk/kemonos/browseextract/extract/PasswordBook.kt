package su.afk.kemonos.browseextract.extract

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class SavedPassword(
    val password: String,
    val lastUsedMs: Long,
    val uses: Int = 1,
)

/** Where the book is kept. A file in the app's own storage; a map in tests. */
interface TextStore {
    fun read(): String?
    fun write(text: String)
}

class FileTextStore(private val file: File) : TextStore {
    override fun read(): String? = file.takeIf { it.isFile }?.readText()
    override fun write(text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) {
            file.writeText(text)
            temp.delete()
        }
    }
}

/**
 * Archive passwords, kept per creator.
 *
 * A creator tends to use one password, or a few, for every post, so the
 * passwords that worked for a creator's archives are tried first on the
 * next ones. The key is the creator's folder name under the download root:
 * that is what the files on disk know about the creator.
 *
 * Kept in the app's private storage only. Nothing here is sent anywhere.
 *
 * Names typed or pasted by hand are cleaned. On the S26 (2026-11-30) a paste
 * brought the creator name plus two line breaks and "11" into the creator
 * field (a one-line field keeps pasted line breaks), and the passwords filed
 * under that name were never tried on the creator's archives. Such names are
 * repaired when the book is read, and a creator is found however its name is
 * written (width, case, spaces).
 */
class PasswordBook(
    private val store: TextStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _book = MutableStateFlow(load())

    /** Creator -> passwords, the most recently used first. */
    val book: StateFlow<Map<String, List<SavedPassword>>> = _book.asStateFlow()

    /** The creator's passwords, under whichever spelling of the name they were filed. */
    fun passwordsFor(creator: String?): List<String> {
        val wanted = creator?.let(::matchKey)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        /** The exact name first, then other spellings; each keeps its own order. */
        return _book.value.entries
            .filter { (name, _) -> matchKey(name) == wanted }
            .sortedByDescending { (name, _) -> name == creator }
            .flatMap { it.value }
            .map { it.password }
            .distinct()
    }

    /**
     * Every password in the book, the most used first: the last resort for an
     * archive whose creator is unknown (outside the download folder) or whose
     * passwords were filed under another name.
     */
    fun allPasswords(): List<String> =
        _book.value.values.flatten()
            .sortedWith(compareByDescending<SavedPassword> { it.uses }.thenByDescending { it.lastUsedMs })
            .map { it.password }
            .distinct()

    /** Records a password that opened one of [creator]'s archives. */
    @Synchronized
    fun remember(creator: String, password: String) {
        val clean = cleanPassword(password)
        val key = keyFor(creator) ?: return
        if (clean.isEmpty()) return
        val current = _book.value[key].orEmpty()
        val previous = current.firstOrNull { it.password == clean }
        val updated = listOf(
            SavedPassword(clean, clock(), (previous?.uses ?: 0) + 1),
        ) + current.filter { it.password != clean }
        save(_book.value + (key to updated))
    }

    /** Adds a password by hand, without it having opened anything yet. */
    @Synchronized
    fun add(creator: String, password: String) {
        val clean = cleanPassword(password)
        val key = keyFor(creator) ?: return
        if (clean.isEmpty()) return
        val current = _book.value[key].orEmpty()
        if (current.any { it.password == clean }) return
        save(_book.value + (key to (current + SavedPassword(clean, clock(), 0))))
    }

    /** The name the book already uses for this creator, or the cleaned one. null: no name at all. */
    private fun keyFor(creator: String): String? {
        val clean = cleanCreator(creator).takeIf { it.isNotEmpty() } ?: return null
        val match = matchKey(clean)
        return _book.value.keys.firstOrNull { matchKey(it) == match } ?: clean
    }

    @Synchronized
    fun forget(creator: String, password: String) {
        val left = _book.value[creator].orEmpty().filter { it.password != password }
        save(if (left.isEmpty()) _book.value - creator else _book.value + (creator to left))
    }

    private fun save(book: Map<String, List<SavedPassword>>) {
        store.write(json.encodeToString(Stored(book)))
        _book.value = book
    }

    /** Reads the book and repairs names written by hand: one creator, one entry. */
    private fun load(): Map<String, List<SavedPassword>> {
        val text = runCatching { store.read() }.getOrNull() ?: return emptyMap()
        val stored = runCatching { json.decodeFromString<Stored>(text).creators }.getOrDefault(emptyMap())
        val repaired = repair(stored)
        if (repaired != stored) runCatching { store.write(json.encodeToString(Stored(repaired))) }
        return repaired
    }

    @Serializable
    private data class Stored(val creators: Map<String, List<SavedPassword>> = emptyMap())

    companion object {
        /** A creator name as typed or pasted: its first line, without spaces around or control characters. */
        fun cleanCreator(raw: String): String = firstLine(raw)

        /** A password as typed or pasted: the same. Spaces inside are kept: they can be part of it. */
        fun cleanPassword(raw: String): String = firstLine(raw)

        private fun firstLine(raw: String): String =
            raw.lineSequence()
                .map { line -> line.filterNot { it.isISOControl() }.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()

        /** One creator however written: full-width letters, case and spaces do not matter. */
        fun matchKey(name: String): String =
            java.text.Normalizer.normalize(cleanCreator(name), java.text.Normalizer.Form.NFKC)
                .lowercase()
                .filterNot { it.isWhitespace() }

        /**
         * Names cleaned; creators that come out the same are merged, each
         * password once with its uses added up and its last use kept.
         */
        fun repair(book: Map<String, List<SavedPassword>>): Map<String, List<SavedPassword>> {
            /** Per creator: (name as stored, cleaned name, passwords). */
            val groups = LinkedHashMap<String, MutableList<Triple<String, String, List<SavedPassword>>>>()
            book.forEach { (name, saved) ->
                val clean = cleanCreator(name)
                if (clean.isEmpty()) return@forEach
                groups.getOrPut(matchKey(clean)) { mutableListOf() } += Triple(name, clean, saved)
            }
            return groups.values.associate { group ->
                /** A name that was stored clean wins and keeps its order first; otherwise the first one. */
                val members = group.sortedByDescending { (stored, clean, _) -> stored == clean }
                val name = members.first().second
                val merged = members.flatMap { it.third }
                    .mapNotNull { saved -> cleanPassword(saved.password).takeIf { it.isNotEmpty() }?.let { saved.copy(password = it) } }
                    .groupBy { it.password }
                    .map { (password, copies) ->
                        SavedPassword(password, copies.maxOf { it.lastUsedMs }, copies.sumOf { it.uses })
                    }
                name to merged
            }.filterValues { it.isNotEmpty() }
        }

        /**
         * The order passwords are tried in: typed now, the creator's own, read
         * from the post and the .txt files beside the archive, then the rest
         * of the book, at most [MAX_OTHERS] of them.
         */
        fun candidates(typed: List<String>, own: List<String>, fromTexts: List<String>, others: List<String>): List<String> {
            val first = (typed + own + fromTexts).map(::cleanPassword).filter { it.isNotEmpty() }.distinct()
            val rest = others.map(::cleanPassword).filter { it.isNotEmpty() && it !in first }.distinct().take(MAX_OTHERS)
            return first + rest
        }

        /** Each try opens the archive and reads its smallest file: cheap, but not free on a big 7z. */
        const val MAX_OTHERS = 30
    }
}
