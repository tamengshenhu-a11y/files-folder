package su.afk.kemonos.browseextract.extract

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ExtractRecord(
    val target: String,
    val files: Int,
    val atMs: Long,
    /** Size of the archive when it was unpacked: a new download under the same name is not "done". */
    val archiveSize: Long,
)

/**
 * Which archives were unpacked, and where to.
 *
 * Needed when the archive is kept after unpacking: the list should still be
 * able to tell finished archives from the ones that wait for a password.
 */
class ExtractedLedger(
    private val store: TextStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _records = MutableStateFlow(load())
    val records: StateFlow<Map<String, ExtractRecord>> = _records.asStateFlow()

    fun isDone(path: String, size: Long): Boolean =
        _records.value[path]?.let { it.archiveSize == size } == true

    @Synchronized
    fun record(path: String, size: Long, target: String, files: Int) {
        save(_records.value + (path to ExtractRecord(target, files, clock(), size)))
    }

    /** Follows a folder that was moved as a whole: records under [from] now point under [into]. */
    @Synchronized
    fun rebase(from: String, into: String) {
        val prefix = from.trimEnd('/') + "/"
        val target = into.trimEnd('/') + "/"
        val moved = _records.value.entries.associate { (path, record) ->
            if (path.startsWith(prefix)) {
                val newTarget = if (record.target.startsWith(prefix)) target + record.target.removePrefix(prefix) else record.target
                (target + path.removePrefix(prefix)) to record.copy(target = newTarget)
            } else {
                path to record
            }
        }
        if (moved != _records.value) save(moved)
    }

    /** Drops entries whose archive is gone: deleted after unpacking, or moved. */
    @Synchronized
    fun prune(exists: (String) -> Boolean) {
        val kept = _records.value.filterKeys(exists)
        if (kept.size != _records.value.size) save(kept)
    }

    private fun save(records: Map<String, ExtractRecord>) {
        store.write(json.encodeToString(Stored(records)))
        _records.value = records
    }

    private fun load(): Map<String, ExtractRecord> {
        val text = runCatching { store.read() }.getOrNull() ?: return emptyMap()
        return runCatching { json.decodeFromString<Stored>(text).records }.getOrDefault(emptyMap())
    }

    @Serializable
    private data class Stored(val records: Map<String, ExtractRecord> = emptyMap())
}
