package su.afk.kemonos.vault.layers

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * What the person left a file at: which layers they turned on or off, and
 * which folders they closed. Back the same when the file is opened again.
 *
 * Kept per file version (path, size, time): a file saved again by the
 * drawing program can have other layers, and the old switches would land on
 * the wrong ones.
 */
class LayerStateStore(context: Context) {
    private val prefs = context.getSharedPreferences("layer_states", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Saved(val toggles: Map<Int, Boolean> = emptyMap(), val collapsed: Set<Int> = emptySet())

    /** [shown]: where the file is in the vault; [file]: the copy read now (its size and time). */
    fun read(shown: File, file: File): Saved? =
        prefs.getString(keyOf(shown, file), null)?.let { runCatching { json.decodeFromString(Saved.serializer(), it) }.getOrNull() }

    fun write(shown: File, file: File, saved: Saved) {
        val key = keyOf(shown, file)
        val edit = prefs.edit()
        if (saved.toggles.isEmpty() && saved.collapsed.isEmpty()) edit.remove(key)
        else edit.putString(key, json.encodeToString(Saved.serializer(), saved))
        /** A few hundred files at most: the oldest go first. */
        if (prefs.all.size > LIMIT) prefs.all.keys.take(prefs.all.size - LIMIT).forEach(edit::remove)
        edit.apply()
    }

    private fun keyOf(shown: File, file: File) = "${shown.path}|${file.length()}|${file.lastModified()}"

    private companion object {
        const val LIMIT = 400
    }
}
