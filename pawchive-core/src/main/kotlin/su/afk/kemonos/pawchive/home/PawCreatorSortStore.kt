package su.afk.kemonos.pawchive.home

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Выбранная сортировка избранного. Живёт в настройках этого приложения и переживает перезапуск. */
@Singleton
class PawCreatorSortStore @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun read(): CreatorSort =
        prefs.getString(KEY, null)
            ?.let { name -> runCatching { CreatorSort.valueOf(name) }.getOrNull() }
            ?: CreatorSort.UPDATED_NEWEST

    fun write(sort: CreatorSort) {
        prefs.edit().putString(KEY, sort.name).commit()
    }

    private companion object {
        const val PREFS = "paw_creators"
        const val KEY = "sort"
    }
}
