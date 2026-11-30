package su.afk.kemonos.pawchive.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Запоминает отмену на диске.
 *
 * WorkManager может поднять ту же работу после смерти процесса. Номер в её
 * аргументах тогда уже не совпадает с записанным, и она выходит, ничего не
 * ставя заново.
 */
@Singleton
class PawDownloadGate @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val generation = DownloadGeneration(
        read = { prefs.getInt(KEY_GENERATION, 0) },
        write = { value -> prefs.edit().putInt(KEY_GENERATION, value).commit() },
    )

    fun current(): Int = generation.current()

    fun cancel() {
        generation.cancel()
        prefs.edit().remove(KEY_SKIP).commit()
    }

    fun isCurrent(token: Int): Boolean = generation.isCurrent(token)

    /** Ссылки, которые этот запуск больше не ставит. 404 сюда же: сам он не повторяется. */
    fun skip(urls: Collection<String>) {
        val next = prefs.getStringSet(KEY_SKIP, emptySet()).orEmpty().toMutableSet()
        urls.map { it.substringBefore('?') }.filter { it.isNotBlank() }.forEach(next::add)
        prefs.edit().putStringSet(KEY_SKIP, next).commit()
    }

    fun skipped(): Set<String> = prefs.getStringSet(KEY_SKIP, emptySet()).orEmpty()

    fun clearSkipped() {
        prefs.edit().remove(KEY_SKIP).commit()
    }

    private companion object {
        const val PREFS = "paw_download_gate"
        const val KEY_GENERATION = "generation"
        const val KEY_SKIP = "skip"
    }
}
