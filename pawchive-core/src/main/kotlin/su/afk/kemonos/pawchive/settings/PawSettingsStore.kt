package su.afk.kemonos.pawchive.settings

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import su.afk.kemonos.pawchive.download.PawFileKind
import javax.inject.Inject
import javax.inject.Singleton

enum class ThumbSize(val viewDp: Int, val decodePx: Int) {
    SMALL(viewDp = 72, decodePx = 216),
    MEDIUM(viewDp = 112, decodePx = 336),
}

data class PawLocalPrefs(
    val thumb: ThumbSize = ThumbSize.SMALL,
    val defaultKinds: Set<PawFileKind> = PawFileKind.ALL,
    val defaultsApplied: Boolean = false,
    /** После успешной распаковки архив удаляется. Пароль при этом уже проверен. */
    val deleteArchiveAfterExtract: Boolean = true,
    val moveOffered: Boolean = false,
    /**
     * Сохранять прямо в корень памяти: /storage/emulated/0/<автор>/<пост>/,
     * без папки приложения. Системный загрузчик всё равно пишет в Downloads,
     * отсюда файл переносится после загрузки.
     */
    val placeAtStorageRoot: Boolean = false,
)

/**
 * Настройки, которые есть только у этой сборки.
 *
 * Папка, Wi-Fi и число одновременных загрузок лежат в общих настройках загрузчика,
 * потому что их читает он. Здесь — то, что загрузчику не нужно: размер миниатюры,
 * типы файлов по умолчанию и отметка, что папка по умолчанию уже записана.
 */
@Singleton
class PawSettingsStore @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also(::addDriveToFullDefaults)
    private val _local = MutableStateFlow(read())
    val local: StateFlow<PawLocalPrefs> = _local.asStateFlow()

    fun read(): PawLocalPrefs = PawLocalPrefs(
        thumb = prefs.getString(KEY_THUMB, null)
            ?.let { runCatching { ThumbSize.valueOf(it) }.getOrNull() }
            ?: ThumbSize.SMALL,
        defaultKinds = prefs.getString(KEY_KINDS, null)
            ?.split(',')
            ?.mapNotNull { runCatching { PawFileKind.valueOf(it) }.getOrNull() }
            ?.toSet()
            ?.ifEmpty { null }
            ?: PawFileKind.ALL,
        defaultsApplied = prefs.getBoolean(KEY_DEFAULTS, false),
        deleteArchiveAfterExtract = prefs.getBoolean(KEY_DELETE_ARCHIVE, true),
        moveOffered = prefs.getBoolean(KEY_MOVE_OFFERED, false),
        placeAtStorageRoot = prefs.getBoolean(KEY_STORAGE_ROOT, false),
    )

    fun setThumb(size: ThumbSize) {
        prefs.edit().putString(KEY_THUMB, size.name).commit()
        _local.value = read()
    }

    fun setDefaultKinds(kinds: Set<PawFileKind>) {
        val stored = kinds.ifEmpty { PawFileKind.ALL }
        prefs.edit().putString(KEY_KINDS, stored.joinToString(",") { it.name }).commit()
        _local.value = read()
    }

    fun setDeleteArchiveAfterExtract(value: Boolean) {
        prefs.edit().putBoolean(KEY_DELETE_ARCHIVE, value).commit()
        _local.value = read()
    }

    fun setPlaceAtStorageRoot(value: Boolean) {
        prefs.edit().putBoolean(KEY_STORAGE_ROOT, value).commit()
        _local.value = read()
    }

    fun markMoveOffered() {
        prefs.edit().putBoolean(KEY_MOVE_OFFERED, true).commit()
        _local.value = read()
    }

    fun markDefaultsApplied() {
        prefs.edit().putBoolean(KEY_DEFAULTS, true).commit()
        _local.value = read()
    }

    /**
     * Ссылки Google Drive появились позже типов. Кто оставил отмеченным всё,
     * хотел «всё» — получает и Drive; выбравшим часть типов ничего не добавляем.
     */
    private fun addDriveToFullDefaults(prefs: android.content.SharedPreferences) {
        if (prefs.getBoolean(KEY_DRIVE_ADDED, false)) return
        val stored = prefs.getString(KEY_KINDS, null)?.split(',')?.toSet()
        val editor = prefs.edit().putBoolean(KEY_DRIVE_ADDED, true)
        val before = PawFileKind.entries.filter { it != PawFileKind.DRIVE }.map { it.name }.toSet()
        if (stored != null && stored.containsAll(before)) {
            editor.putString(KEY_KINDS, (stored + PawFileKind.DRIVE.name).joinToString(","))
        }
        editor.commit()
    }

    private companion object {
        const val PREFS = "paw_settings"
        const val KEY_THUMB = "thumb"
        const val KEY_KINDS = "kinds"
        const val KEY_DEFAULTS = "defaults_applied"
        const val KEY_DELETE_ARCHIVE = "delete_archive"
        const val KEY_MOVE_OFFERED = "move_offered"
        const val KEY_STORAGE_ROOT = "place_at_storage_root"
        const val KEY_DRIVE_ADDED = "kinds_drive_added"
    }
}
