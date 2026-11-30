package su.afk.kemonos.pawchive.archive

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import su.afk.kemonos.download.api.IArchivePasswordRetry
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PawArchivePasswordRetry @Inject constructor(
    private val finisher: PawDownloadFinisher,
) : IArchivePasswordRetry {
    override suspend fun retry(downloadId: Long, password: String): Boolean =
        finisher.retryPassword(downloadId, password)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawArchiveRetryModule {
    @Binds
    @IntoSet
    abstract fun bind(impl: PawArchivePasswordRetry): IArchivePasswordRetry
}
