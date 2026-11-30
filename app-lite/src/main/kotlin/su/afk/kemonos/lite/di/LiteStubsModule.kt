package su.afk.kemonos.lite.di

import androidx.navigation3.runtime.NavKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import su.afk.kemonos.creatorProfile.api.CreatorSyncStatus
import su.afk.kemonos.creatorProfile.api.ICreatorProfileNavigator
import su.afk.kemonos.creatorProfile.api.ICreatorSyncStatus
import su.afk.kemonos.creatorProfile.api.IGetProfileUseCase
import su.afk.kemonos.domain.models.Profile
import su.afk.kemonos.domain.models.Tag
import dagger.multibindings.IntoSet
import su.afk.kemonos.lite.LiteDestination
import su.afk.kemonos.lite.candidates.LiteScreensRegister
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.pikpak.api.BulkDownloadEntry
import su.afk.kemonos.pikpak.api.IBulkDownloadQueue
import su.afk.kemonos.pikpak.api.IPikPakNavigator
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.pikpak.api.model.PikPakEnqueueResult
import su.afk.kemonos.pikpak.api.model.PikPakPostRequest
import su.afk.kemonos.setting.api.useCase.IGetSettingDestinationUseCase
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Пустые реализации того, чего в этой сборке нет.
 *
 * Экраны входа и избранного взяты из фичи профиля целиком, а она умеет вести
 * в облако, в настройки и в чужие экраны. Самих фич здесь нет, поэтому их
 * интерфейсы закрыты заглушками: граф собирается, кнопки ведут в объяснение,
 * а переноса в облако не существует — [LiteTransferEnqueuer.shouldUpload]
 * отвечает «нет», и скачивание всегда идёт на устройство.
 */
@Module
@InstallIn(SingletonComponent::class)
interface LiteStubsModule {

    @Binds
    fun bindCreatorProfileNavigator(impl: LiteCreatorNavigator): ICreatorProfileNavigator

    @Binds
    fun bindPikPakNavigator(impl: LiteUnavailableNavigator): IPikPakNavigator

    @Binds
    fun bindSettingDestination(impl: LiteUnavailableNavigator): IGetSettingDestinationUseCase

    @Binds
    fun bindSyncStatus(impl: LiteSyncStatus): ICreatorSyncStatus

    @Binds
    fun bindGetProfile(impl: LiteNoProfile): IGetProfileUseCase

    @Binds
    fun bindBulkQueue(impl: LiteBulkQueue): IBulkDownloadQueue

    @Binds
    fun bindTransferEnqueuer(impl: LiteTransferEnqueuer): IPikPakTransferEnqueuer

    @Binds
    @IntoSet
    fun bindLiteScreens(impl: LiteScreensRegister): NavRegistrar
}

/** Автор ведёт не к его профилю, а сразу к его файлам: это всё приложение. */
@Singleton
class LiteCreatorNavigator @Inject constructor() : ICreatorProfileNavigator {

    override suspend fun getCreatorProfileDest(service: String, id: String, tag: Tag?): NavKey =
        LiteDestination.Candidates(service = service, creatorId = id, creatorName = "")

    override suspend fun getCommunityChatDest(
        service: String,
        creatorId: String,
        channelId: String,
        channelName: String,
    ): NavKey = LiteDestination.Unavailable
}

@Singleton
class LiteUnavailableNavigator @Inject constructor() : IPikPakNavigator, IGetSettingDestinationUseCase {
    override fun getPikPakDest(): NavKey = LiteDestination.Unavailable
    override fun invoke(): NavKey = LiteDestination.Unavailable
}

/**
 * Шапки автора на экране поста не будет.
 *
 * Она украшение: в эту сборку приходят из списка файлов того же автора, и кто
 * он — уже известно. Ради неё тянуть сюда всю фичу профиля незачем.
 */
@Singleton
class LiteNoProfile @Inject constructor() : IGetProfileUseCase {
    override suspend fun invoke(service: String, id: String): Profile? = null
}

/** Автодогрузки здесь нет, поэтому отметок «скачано» тоже не бывает. */
@Singleton
class LiteSyncStatus @Inject constructor() : ICreatorSyncStatus {
    override val statuses: Flow<Map<String, CreatorSyncStatus>> = flowOf(emptyMap())
}

/** Очереди авторов нет: в этой сборке качают выбранные файлы, а не автора целиком. */
@Singleton
class LiteBulkQueue @Inject constructor() : IBulkDownloadQueue {
    override val entries: StateFlow<List<BulkDownloadEntry>> = MutableStateFlow(emptyList())
    override fun reserve(entry: BulkDownloadEntry, zipFlat: Boolean): Boolean = false
    override fun cancel(key: String) = Unit
    override fun clear() = Unit
    override fun resume() = Unit
}

/** Облака нет. Главное здесь — `shouldUpload() = false`: файлы остаются на устройстве. */
@Singleton
class LiteTransferEnqueuer @Inject constructor() : IPikPakTransferEnqueuer {
    override val isReady: Flow<Boolean> = flowOf(false)
    override suspend fun freeBytes(): Long? = null
    override suspend fun shouldUpload(): Boolean = false
    override suspend fun isZipFlat(): Boolean = true
    override suspend fun setZipFlat(flat: Boolean) = Unit
    override fun observeActiveCount(): Flow<Int> = flowOf(0)
    override fun observePreparingCount(): Flow<Int> = flowOf(0)
    override fun observeUnpackingCount(): Flow<Int> = flowOf(0)
    override suspend fun cancelAll() = Unit
    override suspend fun abortAll() = Unit
    override suspend fun restartCanceled(): Int = 0
    override suspend fun clearDrafts() = Unit
    override suspend fun clearStaleDrafts(): Long = 0L
    override suspend fun forgetCreatorUploads(siteSlug: String, service: String, creatorName: String?) = Unit
    override suspend fun syncCloudIndex(creatorName: String?): Int = 0
    override suspend fun enqueuePost(request: PikPakPostRequest): PikPakEnqueueResult =
        PikPakEnqueueResult(enqueued = 0, skipped = request.files.size)
}
