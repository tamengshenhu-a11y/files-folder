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

    @Binds
    fun bindDownloadRows(impl: su.afk.kemonos.download.data.DownloadRowsImpl): su.afk.kemonos.download.api.IDownloadRows
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ArchiveRetryBindings {
    @Multibinds
    abstract fun archiveRetries(): Set<IArchivePasswordRetry>

    @Multibinds
    abstract fun bulkCancellers(): Set<IBulkDownloadCanceller>

    /** Пусто — о законченных загрузках никому, кроме самой фичи, знать не нужно. */
    @Multibinds
    abstract fun completionListeners(): Set<su.afk.kemonos.download.api.IDownloadCompletionListener>

    /** Не привязана — загрузки идут в Downloads, как раньше. */
    @dagger.BindsOptionalOf
    abstract fun staging(): su.afk.kemonos.download.api.IDownloadStaging

    /** Не привязана — список показывает путь загрузчика, как раньше. */
    @dagger.BindsOptionalOf
    abstract fun relocation(): su.afk.kemonos.download.api.IDownloadRelocation

    /** Не привязана — папку готового файла открывает система. */
    @dagger.BindsOptionalOf
    abstract fun folderOpener(): su.afk.kemonos.download.api.IDownloadFolderOpener

    /** Не привязан — все ссылки обычные, http(s), и качаются как есть. */
    @dagger.BindsOptionalOf
    abstract fun sourceResolver(): su.afk.kemonos.download.api.IDownloadSourceResolver
}
