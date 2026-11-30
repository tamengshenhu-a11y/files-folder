package su.afk.kemonos.pikpak.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.pikpak.domain.useCase.BulkDownloadProgress
import su.afk.kemonos.pikpak.data.PikPakAccountRepository
import su.afk.kemonos.pikpak.data.PikPakDriveRepository
import su.afk.kemonos.pikpak.domain.repository.IPikPakAccountRepository
import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.pikpak.domain.useCase.PikPakTransferEnqueuer
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal interface PikPakRepositoryModule {

    @Binds
    @Singleton
    fun bindAccountRepository(impl: PikPakAccountRepository): IPikPakAccountRepository

    @Binds
    @Singleton
    fun bindDriveRepository(impl: PikPakDriveRepository): IPikPakDriveRepository

    @Binds
    @Singleton
    fun bindTransferEnqueuer(impl: PikPakTransferEnqueuer): IPikPakTransferEnqueuer

    @Binds
    @Singleton
    fun bindBulkDownloadProgress(impl: BulkDownloadProgress): IBulkDownloadProgress
}
