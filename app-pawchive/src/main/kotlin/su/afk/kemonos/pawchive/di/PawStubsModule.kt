package su.afk.kemonos.pawchive.di

import androidx.navigation3.runtime.NavKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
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
import su.afk.kemonos.navigation.NavRegistrar
import su.afk.kemonos.pawchive.PawDestination
import su.afk.kemonos.pawchive.nav.PawScreensRegister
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
 * Экран поста и фича профиля умеют вести в облако, в настройки и в чужие
 * экраны. Самих фич здесь нет, поэтому их интерфейсы закрыты заглушками.
 * Переноса в облако нет: [PawTransferEnqueuer.shouldUpload] отвечает «нет»,
 * и скачивание с экрана поста всегда идёт на устройство.
 */
@Module
@InstallIn(SingletonComponent::class)
interface PawStubsModule {

    @Binds
    fun bindCreatorProfileNavigator(impl: PawCreatorNavigator): ICreatorProfileNavigator

    @Binds
    fun bindPikPakNavigator(impl: PawUnavailableNavigator): IPikPakNavigator

    @Binds
    fun bindSettingDestination(impl: PawUnavailableNavigator): IGetSettingDestinationUseCase

    @Binds
    fun bindSyncStatus(impl: PawSyncStatus): ICreatorSyncStatus

    @Binds
    fun bindGetProfile(impl: PawNoProfile): IGetProfileUseCase

    @Binds
    fun bindBulkQueue(impl: PawBulkQueue): IBulkDownloadQueue

    @Binds
    fun bindTransferEnqueuer(impl: PawTransferEnqueuer): IPikPakTransferEnqueuer

    @Binds
    @IntoSet
    fun bindPawScreens(impl: PawScreensRegister): NavRegistrar
}

/**
 * Шапка поста ведёт обратно к списку постов этого автора.
 *
 * Отдельного экрана профиля в сборке нет: список постов и есть профиль.
 */
@Singleton
class PawCreatorNavigator @Inject constructor() : ICreatorProfileNavigator {

    override suspend fun getCreatorProfileDest(service: String, id: String, tag: Tag?): NavKey =
        PawDestination.Posts(service = service, creatorId = id, creatorName = id)

    override suspend fun getCommunityChatDest(
        service: String,
        creatorId: String,
        channelId: String,
        channelName: String,
    ): NavKey = PawDestination.Unavailable
}

@Singleton
class PawUnavailableNavigator @Inject constructor() : IPikPakNavigator, IGetSettingDestinationUseCase {
    override fun getPikPakDest(): NavKey = PawDestination.Unavailable
    override fun invoke(): NavKey = PawDestination.Unavailable
}

/** Шапку автора экран поста рисует сам, если её попросили. Отдельный профиль не грузим. */
@Singleton
class PawNoProfile @Inject constructor() : IGetProfileUseCase {
    override suspend fun invoke(service: String, id: String): Profile? = null
}

/** Автодогрузки здесь нет, поэтому отметок «скачано» тоже не бывает. */
@Singleton
class PawSyncStatus @Inject constructor() : ICreatorSyncStatus {
    override val statuses: Flow<Map<String, CreatorSyncStatus>> = flowOf(emptyMap())
}

/**
 * Очередь авторов из основной сборки сюда не входит.
 *
 * Массовая загрузка этой сборки идёт своим воркером и своим выбором типов
 * файлов, а не через облачную очередь.
 */
@Singleton
class PawBulkQueue @Inject constructor() : IBulkDownloadQueue {
    override val entries: StateFlow<List<BulkDownloadEntry>> = MutableStateFlow(emptyList())
    override fun reserve(entry: BulkDownloadEntry, zipFlat: Boolean): Boolean = false
    override fun cancel(key: String) = Unit
    override fun clear() = Unit
    override fun resume() = Unit
}

/** Облака нет. Главное здесь — `shouldUpload() = false`: файлы остаются на устройстве. */
@Singleton
class PawTransferEnqueuer @Inject constructor() : IPikPakTransferEnqueuer {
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
