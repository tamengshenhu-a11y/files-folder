package su.afk.kemonos.pawchive.levels

import android.content.Context
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.pawchive.home.CreatorSort
import su.afk.kemonos.pawchive.home.PawCreatorSortStore
import su.afk.kemonos.pawchive.home.sortCreators
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Уровни раздела загрузок: избранные авторы и посты автора.
 *
 * У каждого уровня своя сортировка и свой фильтр ([PawLevelSetting]), и они
 * помнятся, пока их не поменяют. Имена уровней даёт сборка ([PawLevelNames]),
 * те же, что в её других разделах; без неё уровней нет и раздел работает как
 * раньше.
 */
enum class PawLevel {
    CREATOR,
    POST;

    /** Уровни под этим, сверху вниз. */
    fun below(): List<PawLevel> = entries.filter { it.ordinal > ordinal }
}

/** По чему сортировать. [FAVORITED] — только у авторов. */
enum class PawSortKey { NAME, ADDED, FAVORITED }

data class PawLevelSetting(
    val key: PawSortKey = PawSortKey.ADDED,
    val ascending: Boolean = false,
    /** Часть имени (автора) или заголовка (поста); пусто — все. */
    val query: String = "",
) {
    val isFiltered: Boolean get() = query.isNotBlank()

    /** Тот же ключ ещё раз — обратный порядок, как у заголовка столбца. */
    fun pick(next: PawSortKey): PawLevelSetting =
        if (key == next) copy(ascending = !ascending) else copy(key = next, ascending = next == PawSortKey.NAME)

    /** На уровне [level] ключ, которого там нет, становится датой. */
    fun fitFor(level: PawLevel): PawLevelSetting =
        if (key in keysOf(level)) this else copy(key = PawSortKey.ADDED)

    companion object {
        fun keysOf(level: PawLevel): List<PawSortKey> = when (level) {
            PawLevel.CREATOR -> listOf(PawSortKey.NAME, PawSortKey.ADDED, PawSortKey.FAVORITED)
            PawLevel.POST -> listOf(PawSortKey.NAME, PawSortKey.ADDED)
        }
    }
}

/** Имена уровней в сборке, у которой они есть. */
interface PawLevelNames {
    fun name(level: PawLevel): String
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawLevelNamesModule {
    @BindsOptionalOf
    abstract fun optionalLevelNames(): PawLevelNames
}

/** Настройки уровней: пишутся при каждом изменении, читаются при запуске. */
@Singleton
class PawLevelStore @Inject constructor(
    @param:ApplicationContext context: Context,
    private val names: Optional<PawLevelNames>,
    private val creatorSort: PawCreatorSortStore,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Уровни есть только в сборке, которая назвала их. */
    val enabled: Boolean get() = names.isPresent

    fun label(level: PawLevel): String = names.orElse(null)?.name(level) ?: level.name

    private val _settings = MutableStateFlow(PawLevel.entries.associateWith(::load))
    val settings: StateFlow<Map<PawLevel, PawLevelSetting>> = _settings.asStateFlow()

    operator fun get(level: PawLevel): PawLevelSetting = _settings.value[level] ?: default(level)

    fun update(level: PawLevel, transform: (PawLevelSetting) -> PawLevelSetting) {
        save(_settings.value + (level to transform(get(level)).fitFor(level)))
    }

    /** Настройка [level] — ему и всем уровням ниже, разом. */
    fun applyBelow(level: PawLevel) {
        val setting = get(level)
        save(_settings.value + level.below().associateWith { setting.fitFor(it) })
    }

    fun reset(level: PawLevel) = save(_settings.value + (level to default(level)))

    private fun save(next: Map<PawLevel, PawLevelSetting>) {
        if (next == _settings.value) return
        _settings.value = next
        val edit = prefs.edit()
        next.forEach { (level, setting) ->
            edit.putString("${level.name}_key", setting.key.name)
            edit.putBoolean("${level.name}_asc", setting.ascending)
            edit.putString("${level.name}_query", setting.query)
        }
        edit.apply()
    }

    private fun load(level: PawLevel): PawLevelSetting {
        val key = prefs.getString("${level.name}_key", null)
            ?.let { name -> runCatching { PawSortKey.valueOf(name) }.getOrNull() }
            ?: return default(level)
        return PawLevelSetting(
            key = key,
            ascending = prefs.getBoolean("${level.name}_asc", false),
            query = prefs.getString("${level.name}_query", null).orEmpty(),
        ).fitFor(level)
    }

    /** Авторы — с прежней сортировкой избранного; посты — новые сверху, как отдаёт источник. */
    private fun default(level: PawLevel): PawLevelSetting = when (level) {
        PawLevel.CREATOR -> when (creatorSort.read()) {
            CreatorSort.UPDATED_NEWEST -> PawLevelSetting(PawSortKey.ADDED, ascending = false)
            CreatorSort.UPDATED_OLDEST -> PawLevelSetting(PawSortKey.ADDED, ascending = true)
            CreatorSort.FAVORITED_NEWEST -> PawLevelSetting(PawSortKey.FAVORITED, ascending = false)
            CreatorSort.FAVORITED_OLDEST -> PawLevelSetting(PawSortKey.FAVORITED, ascending = true)
        }
        PawLevel.POST -> PawLevelSetting()
    }

    private companion object {
        const val PREFS = "paw_levels"
    }
}

/** Порядок избранных по настройке уровня «автор»; фильтр по имени делает экран. */
fun sortCreators(creators: List<FavoriteArtist>, setting: PawLevelSetting): List<FavoriteArtist> = when (setting.key) {
    PawSortKey.ADDED -> sortCreators(creators, if (setting.ascending) CreatorSort.UPDATED_OLDEST else CreatorSort.UPDATED_NEWEST)
    PawSortKey.FAVORITED -> sortCreators(creators, if (setting.ascending) CreatorSort.FAVORITED_OLDEST else CreatorSort.FAVORITED_NEWEST)
    PawSortKey.NAME -> {
        val byName = compareBy<FavoriteArtist, String>(String.CASE_INSENSITIVE_ORDER) { it.name.ifBlank { it.id } }
            .thenBy { it.service }
            .thenBy { it.id }
        creators.sortedWith(if (setting.ascending) byName else byName.reversed())
    }
}

/**
 * Загруженные посты по настройке уровня «пост»: фильтр по заголовку и порядок.
 * Лента приходит новыми сверху; «по дате» — по дате публикации (или
 * добавления, если её нет).
 */
fun arrangePosts(posts: List<PostDomain>, setting: PawLevelSetting): List<PostDomain> {
    val query = setting.query.trim()
    val kept = if (query.isEmpty()) posts else posts.filter { it.title.orEmpty().contains(query, ignoreCase = true) }
    val order = when (setting.key) {
        PawSortKey.NAME -> compareBy<PostDomain, String>(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() }.thenBy { it.id }
        PawSortKey.ADDED, PawSortKey.FAVORITED -> compareBy<PostDomain> { it.published ?: it.added.orEmpty() }.thenBy { it.id }
    }
    return kept.sortedWith(if (setting.ascending) order else order.reversed())
}
