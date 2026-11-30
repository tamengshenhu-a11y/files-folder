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
 */
class PasswordBook(
    private val store: TextStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _book = MutableStateFlow(load())

    /** Creator -> passwords, the most recently used first. */
    val book: StateFlow<Map<String, List<SavedPassword>>> = _book.asStateFlow()

    fun passwordsFor(creator: String?): List<String> =
        creator?.let { _book.value[it] }.orEmpty().map { it.password }

    /** Records a password that opened one of [creator]'s archives. */
    @Synchronized
    fun remember(creator: String, password: String) {
        val clean = password.trim()
        if (creator.isBlank() || clean.isEmpty()) return
        val current = _book.value[creator].orEmpty()
        val previous = current.firstOrNull { it.password == clean }
        val updated = listOf(
            SavedPassword(clean, clock(), (previous?.uses ?: 0) + 1),
        ) + current.filter { it.password != clean }
        save(_book.value + (creator to updated))
    }

    /** Adds a password by hand, without it having opened anything yet. */
    @Synchronized
    fun add(creator: String, password: String) {
        val clean = password.trim()
        if (creator.isBlank() || clean.isEmpty()) return
        val current = _book.value[creator].orEmpty()
        if (current.any { it.password == clean }) return
        save(_book.value + (creator to (current + SavedPassword(clean, clock(), 0))))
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

    private fun load(): Map<String, List<SavedPassword>> {
        val text = runCatching { store.read() }.getOrNull() ?: return emptyMap()
        return runCatching { json.decodeFromString<Stored>(text).creators }.getOrDefault(emptyMap())
    }

    @Serializable
    private data class Stored(val creators: Map<String, List<SavedPassword>> = emptyMap())
}
