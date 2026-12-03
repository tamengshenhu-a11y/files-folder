package su.afk.kemonos.pawchive.storage

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File

/**
 * Где оказываются готовые загрузки, если не в общей памяти телефона.
 *
 * Не привязан — как и было: `/storage/emulated/0/<корень>/…` с доступом ко
 * всем файлам ([PawStorage.finalRoot]). Приложение, которое хранит файлы в
 * другом месте (Pawchive Vault: зашифрованными в Google Drive), привязывает
 * свою реализацию: файлы переносятся в его собственную папку, распаковываются
 * там же, а дальше их забирает оно ([onPlaced]).
 */
interface PawSaveTarget {

    /** Папка, куда переносятся готовые загрузки: `<папка>/<автор>/<пост>/…`. */
    fun finalRoot(rootName: String): File

    /** Можно ли переносить сейчас. Собственная папка приложения разрешения не требует. */
    fun canPlace(): Boolean = true

    /** Файл перенесён, архив сейчас будет распаковываться: его папку пока не трогать. */
    fun onPlacing(file: File) {}

    /**
     * Файл доведён до места: перенесён и, если это архив, распакован (или
     * ждёт пароля). Всё новое в его папке можно забирать.
     */
    fun onPlaced(file: File) {}

    /**
     * Что показать в настройках вместо выбора папки в общей памяти; null —
     * обычные настройки места сохранения.
     */
    fun settingsDescription(): String? = null
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawSaveTargetModule {
    @BindsOptionalOf
    abstract fun optionalSaveTarget(): PawSaveTarget
}
