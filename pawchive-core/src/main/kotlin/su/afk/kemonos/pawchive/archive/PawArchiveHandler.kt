package su.afk.kemonos.pawchive.archive

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File

/**
 * Распаковка после загрузки, которую может взять на себя приложение,
 * встроившее Pawchive.
 *
 * Не привязан — работает [PawArchiveExtractor], как и было: архив
 * раскрывается в папку поста. Приложение «Pawchive Folder» привязывает свой
 * обработчик: у него другая раскладка папок и пароли, записанные по авторам.
 */
interface PawArchiveHandler {

    /**
     * @param texts тексты поста, в которых может быть пароль.
     * @param extraPasswords пароль, который пользователь ввёл вручную.
     * @param deleteArchive настройка «удалять архив после распаковки».
     */
    suspend fun handle(
        archive: File,
        texts: List<String>,
        extraPasswords: List<String>,
        deleteArchive: Boolean,
    ): ExtractOutcome
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawArchiveHandlerModule {
    @BindsOptionalOf
    abstract fun optionalHandler(): PawArchiveHandler
}
