package su.afk.kemonos.pikpak.di

import javax.inject.Qualifier

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class PikPakDataStore

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class PikPakEncryptedPrefs

/** Клиент авторизации: без интерцептора токенов, иначе обновление зациклится. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class PikPakAuthOkHttp

/** Клиент диска: с заголовками клиента и авто-обновлением токена. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class PikPakDriveOkHttp

/**
 * Клиент передачи файлов: свои таймауты и никакого логирования тел —
 * иначе в лог поехали бы мегабайты.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class PikPakUploadOkHttp
