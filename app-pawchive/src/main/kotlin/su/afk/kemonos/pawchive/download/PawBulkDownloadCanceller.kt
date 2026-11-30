package su.afk.kemonos.pawchive.download

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import su.afk.kemonos.download.api.IBulkDownloadCanceller
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PawBulkDownloadCanceller @Inject constructor(
    private val scheduler: PawDownloadScheduler,
    private val gate: PawDownloadGate,
) : IBulkDownloadCanceller {
    override suspend fun cancelQueuedWork() {
        scheduler.cancelAll()
    }

    override suspend fun forgetUrls(urls: Collection<String>) {
        gate.skip(urls)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PawBulkCancelModule {
    @Binds
    @IntoSet
    abstract fun bind(impl: PawBulkDownloadCanceller): IBulkDownloadCanceller
}
