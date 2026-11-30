package su.afk.kemonos.creatorProfile.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.creatorProfile.api.ICreatorSyncStatus
import su.afk.kemonos.creatorProfile.api.IGetProfileUseCase
import su.afk.kemonos.creatorProfile.data.sync.CreatorSyncStore
import su.afk.kemonos.creatorProfile.domain.useCase.BulkDownloadQueue
import su.afk.kemonos.creatorProfile.domain.useCase.GetProfileUseCase
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal interface UseCaseModule {

    @Binds
    fun bindGetProfileUseCase(impl: GetProfileUseCase): IGetProfileUseCase

    @Binds
    @Singleton
    fun bindBulkDownloadQueue(impl: BulkDownloadQueue): IBulkDownloadQueue

    @Binds
    @Singleton
    fun bindCreatorSyncStatus(impl: CreatorSyncStore): ICreatorSyncStatus
}
