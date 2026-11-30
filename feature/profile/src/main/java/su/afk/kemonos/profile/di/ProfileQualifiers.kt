package su.afk.kemonos.profile.di

import javax.inject.Qualifier

/**
 * Клиент входа через HTML-форму.
 *
 * Редиректы не выполняются: успех от отказа отличается именно адресом в
 * `Location`, а после автоматического перехода этот заголовок уже не увидеть.
 * Базовый адрес не подменяется — форма живёт в корне сайта, а не под `/api/`.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class FormAuthOkHttp
