package su.afk.kemonos.download.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import su.afk.kemonos.download.api.IArchivePasswordRetry
import su.afk.kemonos.download.api.IBulkDownloadCanceller
import su.afk.kemonos.download.api.IDownloadQueueControl
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.download.data.DownloadManagerDataSourceImpl
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.download.domain.usecase.DownloadQueueControl
import su.afk.kemonos.download.util.DownloadUtil
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal interface DownloadModule {

    @Binds
    @Singleton
    fun bindDownloadUtil(impl: DownloadUtil): IDownloadUtil

    @Binds
    @Singleton
    fun bindDownloadManagerDataSource(impl: DownloadManagerDataSourceImpl): DownloadManagerDataSource

    @Binds
    @Singleton
    fun bindDownloadQueueControl(impl: DownloadQueueControl): IDownloadQueueControl
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ArchiveRetryBindings {
    @Multibinds
    abstract fun archiveRetries(): Set<IArchivePasswordRetry>

    @Multibinds
    abstract fun bulkCancellers(): Set<IBulkDownloadCanceller>
}
