package su.afk.kemonos.pawchive.di

import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.download.api.IDownloadSourceResolver
import su.afk.kemonos.pawchive.drive.DriveSourceResolver
import su.afk.kemonos.pawchive.drive.DriveTokenSource

/**
 * Ссылки Google Drive.
 *
 * Резолвер `gdrive://` есть в обеих сборках, но качает такие ссылки только
 * загрузчик самого приложения: в сборке без него ([su.afk.kemonos.download.api.IDownloadStaging.transfersInProcess])
 * пункта Drive в выборе типов нет. Вход Google (токены) приносит приложение;
 * без него качаются только публичные ссылки.
 */
@Module
@InstallIn(SingletonComponent::class)
internal interface PawDriveModule {

    @Binds
    fun bindSourceResolver(impl: DriveSourceResolver): IDownloadSourceResolver

    @BindsOptionalOf
    fun tokenSource(): DriveTokenSource

    @BindsOptionalOf
    fun accountsScreen(): su.afk.kemonos.pawchive.drive.PawDriveAccountsScreen
}
