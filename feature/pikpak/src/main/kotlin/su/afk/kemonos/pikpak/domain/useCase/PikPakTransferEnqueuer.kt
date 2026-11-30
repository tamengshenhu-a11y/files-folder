package su.afk.kemonos.pikpak.domain.useCase

import android.app.NotificationManager
import su.afk.kemonos.pikpak.api.BULK_QUEUE_FOREGROUND_NOTIFICATION_ID
import su.afk.kemonos.pikpak.api.PIKPAK_FOREGROUND_NOTIFICATION_ID
import android.content.Context
import androidx.work.Data
import dagger.hilt.android.qualifiers.ApplicationContext
import com.google.gson.Gson
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.pikpak.api.model.PikPakEnqueueResult
import su.afk.kemonos.pikpak.api.model.PikPakPostRequest
import su.afk.kemonos.pikpak.data.settings.PikPakSettingsStore
import su.afk.kemonos.pikpak.domain.path.PikPakPaths
import su.afk.kemonos.pikpak.domain.repository.IPikPakAccountRepository
import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.pikpak.domain.repository.PikPakPackedArchive
import su.afk.kemonos.pikpak.data.local.PikPakCachePaths
import su.afk.kemonos.pikpak.data.local.PikPakDraftSweeper
import su.afk.kemonos.pikpak.work.PikPakPostPrepareWorker
import su.afk.kemonos.pikpak.work.PostPayload
import su.afk.kemonos.pikpak.work.PostPayloadStore
import su.afk.kemonos.pikpak.work.PostSourceFile
import su.afk.kemonos.pikpak.work.PikPakTransferScheduler
import su.afk.kemonos.pikpak.work.PikPakUnpackWorker
import su.afk.kemonos.storage.api.repository.pikpak.IBulkFailureRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPostArchiveRepository
import su.afk.kemonos.storage.api.repository.pikpak.PostArchive
import su.afk.kemonos.storage.api.repository.pikpak.IPostUploadRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.download.UnpackRevision
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class PikPakTransferEnqueuer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val transfers: IPikPakTransfersRepository,
    private val settingsStore: PikPakSettingsStore,
    private val accountRepository: IPikPakAccountRepository,
    private val scheduler: PikPakTransferScheduler,
    private val drive: IPikPakDriveRepository,
    private val alreadyInCloud: PostAlreadyInCloud,
    private val failures: IBulkFailureRepository,
    private val uploads: IPostUploadRepository,
    private val archives: IPostArchiveRepository,
    private val draftSweeper: PikPakDraftSweeper,
    private val dispatchers: DispatcherProvider,
) : IPikPakTransferEnqueuer {

    override val isReady: Flow<Boolean> =
        combine(
            settingsStore.settings,
            accountRepository.account,
        ) { settings, account -> settings.enabled && account != null }
            .distinctUntilChanged()

    override suspend fun isZipFlat(): Boolean = settingsStore.current().zipFlat

    override suspend fun setZipFlat(flat: Boolean) = settingsStore.setZipFlat(flat)

    /**
     * Считает база.
     *
     * Раньше сюда выгружалась вся очередь, и счётчик пересобирал список из
     * сотен тысяч строк на каждое изменение — а во время загрузки они идут
     * непрерывно, от одного только прогресса.
     */
    override fun observeActiveCount(): Flow<Int> =
        transfers.observeActiveCount().distinctUntilChanged()

    override fun observePreparingCount(): Flow<Int> = scheduler.observePreparingCount()

    override fun observeUnpackingCount(): Flow<Int> = scheduler.observeUnpackingCount()

    override suspend fun cancelAll() {
        /** Без этого воркеры подготовки продолжают качать и ставить новые задачи. */
        scheduler.cancelAll()
        dismissForegroundNotification()

        transfers.pending().forEach { transfer ->
            scheduler.cancel(transfer.id)
            transfers.updateStatus(transfer.id, PikPakTransferStatus.CANCELED)
        }
    }

    override suspend fun abortAll() {
        /** Сначала глушим воркеры, иначе они успеют добавить новые задачи. */
        scheduler.cancelAll()
        dismissForegroundNotification()

        /**
         * Строки удаляются, а не помечаются отменёнными: черновики в кэше
         * тоже удаляются, и возобновлять было бы не из чего.
         */
        transfers.pending().forEach { transfers.delete(it.id) }

        withContext(dispatchers.io) {
            File(context.cacheDir, PikPakPostPrepareWorker.PREPARE_DIR).deleteRecursively()
        }
    }

    /**
     * Снимает уведомление о загрузке.
     *
     * Отменённый воркер не всегда успевает убрать его сам, и в шторке остаётся
     * «идёт загрузка» после того, как пользователь всё остановил.
     */
    private fun dismissForegroundNotification() {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return

            manager.cancel(PIKPAK_FOREGROUND_NOTIFICATION_ID)

            /** У разбора очереди своё уведомление — снимаем и его. */
            manager.cancel(BULK_QUEUE_FOREGROUND_NOTIFICATION_ID)
        }
    }

    override suspend fun clearDrafts() {
        withContext(dispatchers.io) {
            PikPakCachePaths.drafts(context).deleteRecursively()
            File(context.cacheDir, PostPayloadStore.DIR).deleteRecursively()
        }
    }

    override suspend fun clearStaleDrafts(): Long = draftSweeper.sweepStale()

    override suspend fun restartCanceled(): Int {
        val canceled = transfers.byStatus(setOf(PikPakTransferStatus.CANCELED))

        canceled.forEach { transfer ->
            transfers.updateStatus(transfer.id, PikPakTransferStatus.QUEUED, errorMessage = null)
            scheduler.schedule(transfer.id)
        }
        return canceled.size
    }

    override suspend fun freeBytes(): Long? = runCatching {
        val (usage, limit) = drive.quota() ?: return@runCatching null
        limit - usage
    }.getOrNull()

    override suspend fun shouldUpload(): Boolean {
        val settings = settingsStore.current()
        if (!settings.enabled || settings.localOnly) return false

        /** Без аккаунта заливать некуда — заставлять пользователя ждать очередь незачем. */
        return accountRepository.account.first() != null
    }

    override suspend fun forgetCreatorUploads(
        siteSlug: String,
        service: String,
        creatorName: String?,
    ) {
        val creatorKey = "$siteSlug:$service:${creatorName.orEmpty()}"

        runCatching { uploads.forgetCreator(creatorKey) }
            .onFailure { android.util.Log.w("KemonosBulk", "forget uploads failed '$creatorKey'", it) }

        /**
         * И приговоры «файлов нет» тоже.
         *
         * Начать заново — значит не верить ни одной записи об этом авторе.
         * Списка потерянных постов это касается в первую очередь: перебой у
         * источника способен занести туда всего автора целиком.
         */
        runCatching { failures.forgetCreator(service = service, creatorName = creatorName.orEmpty()) }
            .onFailure { android.util.Log.w("KemonosBulk", "forget failures failed '$creatorKey'", it) }

        android.util.Log.i("KemonosBulk", "records forgotten for '$creatorKey'")
    }

    override suspend fun syncCloudIndex(creatorName: String?): Int {
        val settings = settingsStore.current()
        if (!settings.enabled || settings.localOnly) return 0

        val remotePath = PikPakPaths.remotePath(
            remoteRoot = settings.remoteRoot,
            groupByCreator = settings.groupByCreator,
            creatorName = creatorName,
        )

        /**
         * Сбой сверки обход не отменяет: хуже повторной загрузки только
         * незагруженный автор. Но в логе он остаётся — по нему видно, почему
         * пропуск вдруг перестал срабатывать.
         */
        val known = runCatching { drive.ensureFolderIndexed(remotePath) }
            .onFailure { android.util.Log.w("KemonosBulk", "cloud index failed for '$remotePath'", it) }
            .getOrDefault(0)

        reportPackedArchives(remotePath)

        android.util.Log.i("KemonosBulk", "cloud index '$remotePath': $known files known")
        return known
    }

    /**
     * Сколько архивов лежит в папке автора нераспакованными.
     *
     * Прямой ответ на «распаковка работает?»: содержимое открытого архива
     * уезжает в облако вместо него самого, так что каждый оставшийся `.zip` —
     * это тот, к которому не подобрался пароль. По логам это не сходилось
     * никогда: удачная распаковка молчала, а буфер лога живёт сорок минут.
     *
     * Имена уходят в файл рядом с базой — их бывает много, и в логе они
     * только мешают.
     */
    private suspend fun reportPackedArchives(remotePath: String) {
        val packed = runCatching { drive.packedArchiveNames(remotePath) }.getOrDefault(emptyList())
        if (packed.isEmpty()) return

        android.util.Log.i("KemonosBulk", "packed archives left in '$remotePath': ${packed.size}")

        runCatching {
            withContext(dispatchers.io) {
                val dir = File(context.filesDir, REPORTS_DIR).apply { mkdirs() }
                val name = remotePath.replace('/', '_') + "-packed.txt"

                File(dir, name).writeText(packed.joinToString(System.lineSeparator()))
            }
        }
    }

    /**
     * Ставит пост целиком одной задачей подготовки.
     *
     * Разбиение на файлы происходит позже, в воркере: до распаковки
     * архивов неизвестно ни сколько будет файлов, ни как их зовут.
     */
    override suspend fun enqueuePost(request: PikPakPostRequest): PikPakEnqueueResult {
        val settings = settingsStore.current()

        val remotePath = PikPakPaths.remotePath(
            remoteRoot = settings.remoteRoot,
            groupByCreator = settings.groupByCreator,
            creatorName = request.creatorName,
        )

        val files = request.files
            .filter { it.url.isNotBlank() }
            /**
             * Один и тот же файл встречается в посте и как превью, и как вложение:
             * второй раз его качать незачем.
             */
            .distinctBy { it.url }

        if (files.isEmpty()) return PikPakEnqueueResult(enqueued = 0, skipped = 0)

        val postKey = "${request.siteSlug}:${request.service}:${request.postId}"
        val creatorKey = "${request.siteSlug}:${request.service}:${request.creatorName.orEmpty()}"

        /** Начало имён файлов поста: по нему он опознаётся в облачной папке. */
        val prefix = DownloadFileName.prefix(
            postIndex = request.postIndex,
            published = request.postPublished,
            title = request.postTitle,
        )

        /**
         * Собственная запись о выгруженном посте — ответ без оговорок.
         *
         * Ни сети, ни разбора чужих имён файлов: приложение само довело этот
         * пост до конца и это записало. Всё, что ниже, — способы узнать то же
         * самое там, где записи ещё нет.
         */
        if (uploads.isDone(postKey)) {
            /**
             * Выгруженный пост берётся заново ровно в одном случае: у него
             * остался запакованный архив, а разбор паролей с тех пор поумнел.
             *
             * Иначе такой пост не исправить никогда — он записан выгруженным,
             * и никакая правка распаковки до него не доходит. Повтор при этом
             * не зацикливается: воркер запишет исход уже нынешним поколением.
             */
            /**
             * Если запакованная копия лежит в облаке, разбирать её надо оттуда,
             * а не с источника: источник этих файлов уже не отдаёт, а копия
             * никуда не делась.
             */
            if (unpackCloudArchives(request, remotePath, prefix, postKey) > 0) {
                return PikPakEnqueueResult(enqueued = 0, skipped = files.size)
            }

            val retryForArchive = runCatching {
                archives.needsAnotherTry(postKey, UnpackRevision.CURRENT)
            }.getOrDefault(false)

            if (!retryForArchive) {
                return PikPakEnqueueResult(enqueued = 0, skipped = files.size)
            }

            android.util.Log.i("KemonosBulk", "post retried $postKey, archive stayed packed")
        }

        /**
         * Пост, из которого источник уже ничего не отдал, второй раз не берём.
         *
         * Такие остаются навсегда: файлов у источника нет, в облако попасть
         * нечему, и проверка «уже в облаке» их не отсекает. Каждая загрузка
         * автора начиналась с них заново — три попытки на пост по запросу в
         * секунду, — и полоса стояла на них у самого конца. Список чистится
         * с экрана PikPak: после этого их берут заново.
         */
        if (failures.isPermanent(postKey)) {
            /** У источника нечего брать — но архив поста может ждать в облаке. */
            unpackCloudArchives(request, remotePath, prefix, postKey)

            android.util.Log.i("KemonosBulk", "post skipped $postKey, source has no files")
            return PikPakEnqueueResult(enqueued = 0, skipped = files.size)
        }

        /**
         * Сверка с самим облаком — для постов, записи о которых ещё нет.
         *
         * Имя файла собирается из номера поста в ленте, даты и заголовка, и
         * совпадение по нему живёт ровно до первого сдвига: удалённый старый
         * пост меняет нумерацию, автор правит заголовок. Поэтому сработавшая
         * сверка сразу записывается — и по этому посту больше не повторяется.
         */
        if (alreadyInCloud(
                remotePath = remotePath,
                postIndex = request.postIndex,
                published = request.postPublished,
                title = request.postTitle,
                sourceCount = files.size,
            )
        ) {
            unpackCloudArchives(request, remotePath, prefix, postKey)

            runCatching { uploads.markDone(postKey, creatorKey, request.postId, files.size) }
            return PikPakEnqueueResult(enqueued = 0, skipped = files.size)
        }

        /**
          * Ссылки и текст поста уезжают в файл: в Data они не помещаются, и
          * пост с тремя десятками вложений ронял весь обход ленты.
          */
        val payloadPath = withContext(dispatchers.io) {
            PostPayloadStore.write(
                context = context,
                postKey = postKey,
                payload = PostPayload(
                    files = files.map { PostSourceFile(url = it.url, fileName = it.fileName) },
                    postText = request.postText,
                ),
            )
        }

        scheduler.schedulePostPreparation(
            postKey = postKey,
            data = Data.Builder()
                .putString(PikPakPostPrepareWorker.KEY_POST_ID, request.postId)
                .putString(PikPakPostPrepareWorker.KEY_PAYLOAD, payloadPath)
                .putString(PikPakPostPrepareWorker.KEY_SITE, request.siteSlug)
                .putString(PikPakPostPrepareWorker.KEY_SERVICE, request.service)
                .putString(PikPakPostPrepareWorker.KEY_CREATOR, request.creatorName)
                .putString(PikPakPostPrepareWorker.KEY_POST_TITLE, request.postTitle)
                .putString(PikPakPostPrepareWorker.KEY_POST_PUBLISHED, request.postPublished)
                .putInt(PikPakPostPrepareWorker.KEY_POST_INDEX, request.postIndex ?: 0)
                .putString(PikPakPostPrepareWorker.KEY_REMOTE_PATH, remotePath)
                /** Локальная раскладка совпадает с облачной: одна и та же папка в двух местах. */
                .putString(PikPakPostPrepareWorker.KEY_DOWNLOADS_PATH, remotePath)
                .build(),
        )

        android.util.Log.i(
            "KemonosBulk",
            "post queued $postKey files=${files.size} title='${request.postTitle.orEmpty()}'",
        )

        return PikPakEnqueueResult(enqueued = files.size, skipped = 0)
    }

    /**
     * Ставит разбор архивов поста, оставшихся в облаке запакованными.
     *
     * Единственная дорога к их содержимому. Файлов у источника давно нет — на
     * запрос он отвечает 404, — а копия архива лежит в облаке ровно потому, что
     * в своё время пароль подобрать не удалось. Качается она оттуда же, куда
     * потом уедет содержимое, так что источника это не касается вовсе.
     *
     * Вызывается только там, где пост и так пропускается: пока пост качают
     * обычным путём, его архивом занимается воркер подготовки, и две дороги к
     * одному файлу сошлись бы в облаке дублем.
     *
     * @return сколько архивов поставлено в разбор.
     */
    private suspend fun unpackCloudArchives(
        request: PikPakPostRequest,
        remotePath: String,
        prefix: String,
        postKey: String,
    ): Int {
        if (remotePath.isBlank()) return 0

        /** Спрашивается слепок папки в базе: сети здесь нет. */
        val packed = runCatching { drive.packedArchivesOfPost(remotePath, prefix) }
            .onFailure { android.util.Log.w("KemonosBulk", "packed lookup failed $postKey", it) }
            .getOrDefault(emptyList())

        if (packed.isEmpty()) return 0

        val records = runCatching { archives.ofPost(postKey) }.getOrDefault(emptyList())

        /**
         * Архив, который нынешний разбор уже пробовал, второй раз не берём:
         * тем же перебором он не откроется и сегодня, а весит гигабайты.
         * Правка подбора пароля поднимает поколение — и они пойдут заново.
         */
        val tried = records
            .filter { it.unpackRevision >= UnpackRevision.CURRENT }
            .associateBy { it.archiveName }

        /** Разобранные ждут только одного: чтобы их содержимое доехало. */
        trashEmptiedArchives(
            request = request,
            remotePath = remotePath,
            archives = packed.filter { tried[it.name]?.unpacked == true },
            records = tried,
        )

        val pending = packed.filterNot { it.name in tried }
        if (pending.isEmpty()) return 0

        /** Текст поста — источник пароля, и в Data он не помещается. */
        val payloadPath = withContext(dispatchers.io) {
            PostPayloadStore.write(
                context = context,
                postKey = "$postKey:unpack",
                payload = PostPayload(files = emptyList(), postText = request.postText),
            )
        }

        pending.forEach { archive ->
            scheduler.scheduleUnpack(
                archiveKey = archive.id,
                data = Data.Builder()
                    .putString(PikPakUnpackWorker.KEY_FILE_ID, archive.id)
                    .putString(PikPakUnpackWorker.KEY_ARCHIVE_NAME, archive.name)
                    .putString(PikPakUnpackWorker.KEY_REMOTE_PATH, remotePath)
                    .putString(PikPakUnpackWorker.KEY_PAYLOAD, payloadPath)
                    .putString(PikPakUnpackWorker.KEY_POST_ID, request.postId)
                    .putInt(PikPakUnpackWorker.KEY_POST_INDEX, request.postIndex ?: 0)
                    .putString(PikPakUnpackWorker.KEY_POST_PUBLISHED, request.postPublished)
                    .putString(PikPakUnpackWorker.KEY_POST_TITLE, request.postTitle)
                    .putString(PikPakUnpackWorker.KEY_SITE, request.siteSlug)
                    .putString(PikPakUnpackWorker.KEY_SERVICE, request.service)
                    .putString(PikPakUnpackWorker.KEY_CREATOR, request.creatorName)
                    .build(),
            )
        }

        android.util.Log.i("KemonosBulk", "cloud unpack queued $postKey archives=${pending.size}")

        return pending.size
    }

    /**
     * Убирает из облака архив, содержимое которого уже лежит там же.
     *
     * Раньше архив убирали сразу, как содержимое встало в очередь на выгрузку,
     * — то есть задолго до того, как оно там оказывалось. У источника этих
     * файлов давно нет, и оборвись выгрузка в этом промежутке, взять их было бы
     * неоткуда: ни архива, ни файлов. Теперь архив ждёт, пока в папке не
     * окажутся все его файлы — столько, сколько из него вышло.
     */
    private suspend fun trashEmptiedArchives(
        request: PikPakPostRequest,
        remotePath: String,
        archives: List<PikPakPackedArchive>,
        records: Map<String, PostArchive>,
    ) {
        archives.forEach { archive ->
            /** Без числа файлов проверить нечего: такой архив оставляем как есть. */
            val expected = records[archive.name]?.entryCount ?: 0
            if (expected <= 0) return@forEach

            val archiveIndex = DownloadFileName.archiveIndexOf(archive.name) ?: return@forEach

            val entryPrefix = DownloadFileName.archiveEntryPrefix(
                postIndex = request.postIndex,
                published = request.postPublished,
                title = request.postTitle,
                archiveIndex = archiveIndex,
            )

            val arrived = runCatching { drive.namesWithPrefix(remotePath, entryPrefix) }
                .getOrDefault(emptyList())

            if (arrived.size < expected) {
                android.util.Log.i(
                    "KemonosBulk",
                    "'${archive.name}' kept: ${arrived.size}/$expected of its files are up",
                )
                return@forEach
            }

            runCatching {
                drive.trashFile(
                    remotePath = remotePath,
                    fileName = archive.name,
                    fileId = archive.id,
                )
            }.onSuccess {
                android.util.Log.i("KemonosBulk", "'${archive.name}' removed, all $expected files are up")
            }.onFailure {
                android.util.Log.w("KemonosBulk", "could not remove '${archive.name}'", it)
            }
        }
    }

    /**
     * Возвращает в работу задачи, оставшиеся незавершёнными.
     *
     * WorkManager переживает перезапуск сам, но задачу могли отменить вручную
     * или потерять вместе с очисткой данных — тогда строка в БД осталась,
     * а воркера под неё нет.
     */
    suspend fun resumePending() {
        transfers.pending().forEach { scheduler.schedule(it.id) }
    }
    private companion object {
        /** Рядом с базой: файл переживает и перезапуск, и очистку кэша. */
        const val REPORTS_DIR = "reports"
    }

}
