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

    private val retries = RetryBudget(
        read = { name -> prefs.getInt(KEY_FAILURES + name, 0) },
        write = { name, value ->
            prefs.edit().apply {
                if (value == null) remove(KEY_FAILURES + name) else putInt(KEY_FAILURES + name, value)
            }.commit()
        },
        maxRetries = MAX_RETRIES,
    )

    fun current(): Int = generation.current()

    fun cancel() {
        generation.cancel()
        prefs.edit().apply {
            remove(KEY_SKIP)
            prefs.all.keys.filter { it.startsWith(KEY_FAILURES) }.forEach(::remove)
        }.commit()
    }

    /** Очередь [uniqueName] упала с ошибкой. true — пусть WorkManager повторит. */
    fun retryAfterFailure(uniqueName: String): Boolean = retries.failed(uniqueName)

    fun clearFailures(uniqueName: String) = retries.reset(uniqueName)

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
        const val KEY_FAILURES = "failures:"

        /** Столько же, сколько давал прежний счёт по запускам: три повтора. */
        const val MAX_RETRIES = 3
    }
}
