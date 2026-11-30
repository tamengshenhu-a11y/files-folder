package su.afk.kemonos.pikpak.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dagger.hilt.android.qualifiers.ApplicationContext
import su.afk.kemonos.pikpak.data.settings.PikPakSettingsStore
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Постановка задач переноса в WorkManager.
 *
 * Одна задача = один файл: пост из тридцати вложений иначе падал бы целиком
 * из-за одного битого файла, а перезапуск начинал бы всё заново.
 */
@Singleton
internal class PikPakTransferScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsStore: PikPakSettingsStore,
) {

    /**
     * Ставит подготовку поста: скачать всё, распаковать, пронумеровать.
     *
     * Отдельная задача на пост, а не на файл: номера файлов зависят
     * друг от друга и от содержимого архивов.
     */
    suspend fun schedulePostPreparation(postKey: String, data: Data) {
        val settings = settingsStore.current()

        val request = OneTimeWorkRequestBuilder<PikPakPostPrepareWorker>()
            .setConstraints(constraintsOf(settings.wifiOnly))
            .setInputData(data)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG_ALL)
            .addTag(TAG_PREPARE)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "$PREPARE_PREFIX$postKey",
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    /** Разбор архива, уже лежащего в облаке: по одной работе на архив. */
    suspend fun scheduleUnpack(archiveKey: String, data: Data) {
        val settings = settingsStore.current()

        val request = OneTimeWorkRequestBuilder<PikPakUnpackWorker>()
            .setConstraints(constraintsOf(settings.wifiOnly))
            .setInputData(data)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG_ALL)
            /**
             * Та же метка, что у подготовки постов: по ней очередь понимает,
             * что работа ещё идёт. Без неё автор считался законченным сразу
             * после обхода ленты — обход-то весь из пропусков и занимает
             * секунды, — очередь объявляла себя пустой и сметала черновики
             * из-под уже качавшихся архивов.
             */
            .addTag(TAG_PREPARE)
            .addTag(TAG_UNPACK)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "$UNPACK_PREFIX$archiveKey",
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    suspend fun schedule(transferId: String) {
        val settings = settingsStore.current()

        val request = OneTimeWorkRequestBuilder<PikPakTransferWorker>()
            .setConstraints(constraintsOf(settings.wifiOnly))
            .setInputData(
                Data.Builder()
                    .putString(PikPakTransferWorker.KEY_TRANSFER_ID, transferId)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG_ALL)
            .build()

        /**
         * KEEP по уникальному имени: повторное нажатие «отправить пост» не должно
         * запускать второй воркер на тот же файл.
         */
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName(transferId),
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    /**
     * Сколько постов ещё готовится.
     *
     * Очередь авторов раньше определяла готовность по общему счётчику
     * прогресса, а его двигают и воркеры предыдущего автора: счётчик добегал
     * до конца раньше времени, и автор бросался недокачанным.
     */
    fun observePreparingCount(): Flow<Int> =
        WorkManager.getInstance(context)
            .getWorkInfosByTagFlow(TAG_PREPARE)
            .map { infos -> infos.count { !it.state.isFinished } }
            .distinctUntilChanged()

    /** Сколько архивов ещё разбирается: по нему полоса и показывает стадию. */
    fun observeUnpackingCount(): Flow<Int> =
        WorkManager.getInstance(context)
            .getWorkInfosByTagFlow(TAG_UNPACK)
            .map { infos -> infos.count { !it.state.isFinished } }
            .distinctUntilChanged()

    fun cancel(transferId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(transferId))
    }

    /**
     * Снимает все работы фичи: и переносы, и подготовку постов.
     *
     * Метка задаётся при постановке и в уже запланированную работу не
     * добавляется, поэтому снимать надо по той, что есть у всех версий:
     * новая метка не достала бы до сотен задач, поставленных до обновления.
     */
    fun cancelAll() {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_ALL)
    }

    /**
     * Требование сети ставится только ради режима «только Wi-Fi».
     *
     * NetworkType.CONNECTED выглядит безобидно, но заставляет WorkManager
     * следить за состоянием сети и перезапускать работу на каждое его
     * изменение. Собственная же загрузка меняет его непрерывно — меняются
     * заявленная полоса и уровень сигнала, — и воркеры начинают качать один
     * и тот же пост по кругу. Обрыв связи воркеры и так переживают: файл
     * пропускается, задача повторяется.
     */
    private fun constraintsOf(wifiOnly: Boolean): Constraints = Constraints.Builder()
        .apply { if (wifiOnly) setRequiredNetworkType(NetworkType.UNMETERED) }
        .setRequiresStorageNotLow(true)
        .build()

    private fun uniqueName(transferId: String): String = "$WORK_PREFIX$transferId"

    private companion object {
        const val WORK_PREFIX = "pikpak_transfer_"
        const val PREPARE_PREFIX = "pikpak_post_"
        const val UNPACK_PREFIX = "pikpak_unpack_"
        const val TAG_ALL = "pikpak_transfer"
        const val TAG_PREPARE = "pikpak_prepare"
        const val TAG_UNPACK = "pikpak_unpack"
        const val BACKOFF_SECONDS = 30L
    }
}
