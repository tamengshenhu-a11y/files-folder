package su.afk.kemonos.pawchive.archive

import android.os.Environment
import android.os.SystemClock
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.download.api.IDownloadRelocation
import su.afk.kemonos.download.api.IDownloadStaging
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.pawchive.storage.relocatedPath
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Для списка загрузок: куда [PawDownloadFinisher] переносит готовый файл.
 *
 * Правило то же, что у переноса: `<основа>/<папка>/<остальное>` →
 * `<итоговая папка>/<остальное>`, где основа — временная папка приложения
 * или Downloads. Пока доступа ко всем файлам нет, файл никуда не уходит, и
 * список показывает путь загрузчика.
 */
@Singleton
class PawDownloadRelocation @Inject constructor(
    private val settings: PawSettingsStore,
    private val staging: Optional<IDownloadStaging>,
    private val saveTarget: Optional<su.afk.kemonos.pawchive.storage.PawSaveTarget>,
) : IDownloadRelocation {

    private val bases: List<String> by lazy {
        listOfNotNull(
            staging.orElse(null)?.root(),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        ).map { it.absolutePath }
    }

    /** Проверка доступа — вызов в систему: не на каждый пункт, а раз в несколько секунд. */
    @Volatile private var accessCheckedAt = 0L
    @Volatile private var canMove = false

    override fun currentPath(downloaderPath: String): String? {
        if (!canMoveNow()) return null
        return relocatedPath(downloaderPath, bases) { rootName ->
            saveTarget.orElse(null)?.finalRoot(rootName)?.absolutePath
                ?: PawStorage.finalRoot(rootName, settings.local.value.placeAtStorageRoot).absolutePath
        }
    }

    private fun canMoveNow(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (accessCheckedAt == 0L || now - accessCheckedAt > ACCESS_RECHECK_MS) {
            canMove = saveTarget.orElse(null)?.canPlace() ?: PawStorage.canWriteSharedRoot()
            accessCheckedAt = now
        }
        return canMove
    }

    private companion object {
        const val ACCESS_RECHECK_MS = 3_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawDownloadRelocationModule {
    @Binds
    abstract fun bind(impl: PawDownloadRelocation): IDownloadRelocation
}
