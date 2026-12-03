package su.afk.kemonos.vault.files

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The levels of the save layout, by the same name in every menu:
 * サービス / 作者 / 投稿 / ファイル / フォルダ内.
 *
 * Each level has its own sort and filter ([LevelSetting]), so the order that
 * suits creators (newest first) does not have to be the order of a post's
 * pictures (by name).
 */
enum class Level(val label: String) {
    SERVICE("サービス"),
    CREATOR("作者"),
    POST("投稿"),
    FILES("ファイル"),
    INNER("フォルダ内");

    /** This level and every one under it, top first. */
    fun andBelow(): List<Level> = entries.filter { it.ordinal >= ordinal }

    fun below(): List<Level> = entries.filter { it.ordinal > ordinal }

    companion object {
        /**
         * The level of what is listed inside a folder [depth] segments below the
         * root: at the root, the folders there (creators, or services first).
         *
         * @param creatorDepth where the creator folder is ([RootLayout.creatorDepth]);
         *        null when posts sit at the top.
         */
        fun at(depth: Int, creatorDepth: Int?): Level {
            if (creatorDepth == null) {
                return when (depth) {
                    0 -> POST
                    1 -> FILES
                    else -> INNER
                }
            }
            return when {
                depth < creatorDepth -> SERVICE
                depth == creatorDepth -> CREATOR
                depth == creatorDepth + 1 -> POST
                depth == creatorDepth + 2 -> FILES
                else -> INNER
            }
        }

        /** Levels that exist in this layout, top first. */
        fun present(creatorDepth: Int?): List<Level> = when (creatorDepth) {
            null -> listOf(POST, FILES, INNER)
            0 -> listOf(CREATOR, POST, FILES, INNER)
            else -> entries.toList()
        }
    }
}

/**
 * Sort and filter of one level.
 *
 * @param extensions formats kept; empty keeps all.
 * @param query part of the name; blank keeps all.
 */
@Serializable
data class LevelSetting(
    val key: SortKey = SortKey.NAME,
    val ascending: Boolean = true,
    val extensions: Set<String> = emptySet(),
    val query: String = "",
) {
    val order: SortOrder get() = SortOrder(key, ascending)
    val filter: ListFilter get() = ListFilter(extensions, query)
    val isFiltered: Boolean get() = filter.isActive

    fun withOrder(order: SortOrder) = copy(key = order.key, ascending = order.ascending)

    fun withFilter(filter: ListFilter) = copy(extensions = filter.extensions, query = filter.query)

    /** Picking the key that is already on flips the direction, like a column header. */
    fun pick(next: SortKey): LevelSetting =
        if (key == next) copy(ascending = !ascending)
        else copy(key = next, ascending = next == SortKey.NAME || next == SortKey.FORMAT)
}

/** Every level's setting in one menu. Plain data: testable off-device. */
@Serializable
data class LevelSettings(val byLevel: Map<Level, LevelSetting> = emptyMap()) {

    operator fun get(level: Level): LevelSetting = byLevel[level] ?: LevelSetting()

    fun with(level: Level, setting: LevelSetting) = copy(byLevel = byLevel + (level to setting))

    /** [level]'s setting for it and every level under it, at once. */
    fun applyBelow(level: Level): LevelSettings {
        val setting = get(level)
        return copy(byLevel = byLevel + level.below().associateWith { setting })
    }

    /** Levels whose setting differs from the default, for the overview. */
    fun changed(): List<Level> = Level.entries.filter { get(it) != LevelSetting() }
}

/**
 * Where a menu keeps its level settings: written on every change, read at
 * start, so they hold until changed again — across folders and launches.
 */
class LevelStore(context: Context, menu: String) {
    private val prefs = context.getSharedPreferences("levels", Context.MODE_PRIVATE)
    private val key = "menu_$menu"
    private val json = Json { ignoreUnknownKeys = true }

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<LevelSettings> = _settings.asStateFlow()

    val value: LevelSettings get() = _settings.value

    operator fun get(level: Level): LevelSetting = _settings.value[level]

    fun update(level: Level, transform: (LevelSetting) -> LevelSetting) =
        save(_settings.value.with(level, transform(_settings.value[level])))

    fun applyBelow(level: Level) = save(_settings.value.applyBelow(level))

    fun reset(level: Level) = save(_settings.value.copy(byLevel = _settings.value.byLevel - level))

    private fun save(next: LevelSettings) {
        if (next == _settings.value) return
        _settings.value = next
        prefs.edit().putString(key, json.encodeToString(LevelSettings.serializer(), next)).apply()
    }

    private fun load(): LevelSettings =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString(LevelSettings.serializer(), it) }.getOrNull() }
            ?: LevelSettings()

    companion object {
        const val BROWSE = "browse"
        const val EXTRACT = "extract"
        const val EDIT = "edit"
        const val WALLPAPER = "wallpaper"
    }
}
