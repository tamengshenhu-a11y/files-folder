package su.afk.kemonos.pikpak.data

import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import su.afk.kemonos.pikpak.data.api.PikPakDriveApi
import su.afk.kemonos.pikpak.data.dto.drive.CreateFileRequestDto
import su.afk.kemonos.pikpak.data.dto.drive.BatchIdsRequestDto
import su.afk.kemonos.pikpak.data.dto.drive.CreateFolderRequestDto
import su.afk.kemonos.pikpak.data.dto.drive.FileDto
import su.afk.kemonos.pikpak.data.dto.drive.KIND_FOLDER
import su.afk.kemonos.pikpak.data.dto.drive.PHASE_COMPLETE
import su.afk.kemonos.pikpak.data.oss.OssCredentials
import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.pikpak.domain.repository.PikPakCreateFileResult
import su.afk.kemonos.pikpak.domain.repository.PikPakExistingFile
import su.afk.kemonos.pikpak.domain.repository.PikPakPackedArchive
import su.afk.kemonos.pikpak.domain.repository.PikPakUnfinishedFile
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakIndexRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakIndexedFile
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider

internal class PikPakApiException(message: String) : IOException(message)

@Singleton
internal class PikPakDriveRepository @Inject constructor(
    private val api: PikPakDriveApi,
    private val index: IPikPakIndexRepository,
    private val dispatchers: DispatcherProvider,
) : IPikPakDriveRepository {

    /**
     * Путь → id папки.
     *
     * Пост из десяти файлов иначе десять раз проходил бы одну и ту же цепочку
     * «найти или создать». Кэш живёт в памяти процесса: id папок стабильны.
     */
    private val folderIds = mutableMapOf<String, String>()

    /** Обратная сторона [folderIds]: слепок в базе лежит под путём, а не под id. */
    private val pathByFolderId = mutableMapOf<String, String>()
    private val folderMutex = Mutex()

    /**
     * id папки → её содержимое по именам.
     *
     * Проверка дублей идёт по каждому файлу, а листинг папки с сотнями
     * вложений стоит дорого: перечитываем её один раз и дополняем по мере
     * загрузок.
     */
    private val folderContents = mutableMapOf<String, MutableMap<String, FileDto>>()
    private val contentsMutex = Mutex()

    override suspend fun ensureFolderPath(path: String): String =
        walk(path = path, create = true) ?: PikPakClientConfig.ROOT_PARENT_ID

    override suspend fun findFolderPath(path: String): String? = walk(path = path, create = false)

    private suspend fun walk(path: String, create: Boolean): String? = withContext(dispatchers.io) {
        val segments = path.split('/')
            .map(String::trim)
            .filter(String::isNotEmpty)

        if (segments.isEmpty()) return@withContext PikPakClientConfig.ROOT_PARENT_ID

        folderMutex.withLock {
            var parentId = PikPakClientConfig.ROOT_PARENT_ID
            var walked = ""

            segments.forEach { segment ->
                walked = if (walked.isEmpty()) segment else "$walked/$segment"

                val cached = folderIds[walked]
                if (cached != null) {
                    parentId = cached
                    return@forEach
                }

                val resolved = findFolder(parentId, segment)
                    ?: if (create) createFolder(parentId, segment) else return@withLock null

                folderIds[walked] = resolved
                pathByFolderId[resolved] = walked
                parentId = resolved
            }

            parentId
        }
    }

    override suspend fun ensureFolderIndexed(remotePath: String): Int = withContext(dispatchers.io) {
        if (remotePath.isBlank()) return@withContext 0

        /**
         * Свежий слепок разворачивать в память незачем — довольно того, что он
         * есть. У автора с сотнями тысяч файлов это была четверть гигабайта
         * объектов на каждый заход очереди, а нужно от них было одно число.
         */
        val verifiedAt = index.verifiedAtMs(remotePath)
        if (verifiedAt != null && System.currentTimeMillis() - verifiedAt <= SNAPSHOT_TTL_MS) {
            return@withContext index.count(remotePath)
        }

        /** Проход по пути заодно связывает id папки с путём — под ним лежит слепок. */
        val folderId = findFolderPath(remotePath) ?: return@withContext 0

        /** Слепка нет или он устарел: перечитываем у сервера и сохраняем. */
        contents(folderId).size
    }

    override suspend fun packedArchiveNames(remotePath: String): List<String> =
        withContext(dispatchers.io) { index.packedArchiveNames(remotePath) }

    override suspend fun packedArchivesOfPost(
        remotePath: String,
        prefix: String,
    ): List<PikPakPackedArchive> = withContext(dispatchers.io) {
        index.packedArchivesWithPrefix(remotePath, prefix).mapNotNull { file ->
            file.fileId?.let { PikPakPackedArchive(id = it, name = file.fileName) }
        }
    }

    override suspend fun downloadLink(fileId: String): String? = withContext(dispatchers.io) {
        val body = api.file(fileId).body() ?: return@withContext null

        /** Прямая ссылка, а если её нет — первая из медиа-вариантов. */
        body.webContentLink?.takeIf { it.isNotBlank() }
            ?: body.medias.orEmpty().firstNotNullOfOrNull { it.link?.url?.takeIf(String::isNotBlank) }
    }

    override suspend fun namesWithPrefix(remotePath: String, prefix: String): List<String> =
        withContext(dispatchers.io) { index.namesWithPrefix(remotePath, prefix) }

    override suspend fun findFile(parentId: String, name: String): PikPakExistingFile? = withContext(dispatchers.io) {
        /**
         * Спрашиваем базу про один файл, а не разворачиваем всю папку в память.
         *
         * У автора их бывают десятки тысяч, а проверка идёт на каждый файл:
         * слепок папки целиком съедал почти всю кучу процесса.
         */
        pathByFolderId[parentId]?.let { path ->
            index.file(path, name)?.let { stored ->
                if (stored.kind == KIND_FOLDER || stored.phase != PHASE_COMPLETE) {
                    return@withContext null
                }

                return@withContext PikPakExistingFile(id = stored.fileId, sizeBytes = stored.sizeBytes)
            }
        }

        val file = contents(parentId)[name] ?: return@withContext null
        if (file.kind == KIND_FOLDER) return@withContext null

        /**
         * Незавершённая запись занимает имя, но файлом ещё не является:
         * приняв её за дубль, мы навсегда пропустили бы настоящую загрузку.
         */
        if (file.phase != PHASE_COMPLETE) return@withContext null

        PikPakExistingFile(id = file.id, sizeBytes = file.size?.toLongOrNull())
    }

    override suspend fun childFolderNames(parentId: String): Set<String> = withContext(dispatchers.io) {
        contents(parentId).values
            .filter { it.kind == KIND_FOLDER }
            .mapNotNullTo(mutableSetOf()) { it.name }
    }

    override suspend fun unfinishedFiles(parentId: String): List<PikPakUnfinishedFile> = withContext(dispatchers.io) {
        contents(parentId).values
            .filter { it.kind != KIND_FOLDER && it.phase != PHASE_COMPLETE }
            .mapNotNull { file ->
                val id = file.id ?: return@mapNotNull null
                val name = file.name ?: return@mapNotNull null
                PikPakUnfinishedFile(id = id, name = name)
            }
    }

    override suspend fun trash(parentId: String, ids: List<String>): Unit = withContext(dispatchers.io) {
        ids.chunked(TRASH_BATCH).forEach { batch ->
            api.batchTrash(BatchIdsRequestDto(ids = batch)).requireBody("batchTrash")
        }

        /** Папка изменилась: закэшированный список стал враньём. */
        contentsMutex.withLock { folderContents.remove(parentId) }
    }

    override suspend fun trashFile(remotePath: String, fileName: String, fileId: String) {
        val parentId = findFolderPath(remotePath)

        api.batchTrash(BatchIdsRequestDto(ids = listOf(fileId))).requireBody("batchTrash")

        withContext(dispatchers.io) { index.markMissing(remotePath, fileName) }

        /** Папка изменилась: закэшированный список стал враньём. */
        parentId?.let { contentsMutex.withLock { folderContents.remove(it) } }
    }

    override suspend fun createFile(
        name: String,
        size: Long,
        gcid: String,
        parentId: String,
    ): PikPakCreateFileResult = withContext(dispatchers.io) {
        val response = api.createFile(
            CreateFileRequestDto(
                name = name,
                size = size,
                hash = gcid,
                parentId = parentId,
            )
        )
        val body = response.requireBody("createFile($name)")

        /** Файл теперь в папке: следующий дубль должен находиться без запроса. */
        body.file?.let { remember(parentId, it) }

        val params = body.resumable?.params
        val credentials = params?.toCredentialsOrNull()

        /**
         * Отсутствие кредов — не ошибка: так выглядит «мгновенная» загрузка,
         * когда сервер узнал файл по хэшу.
         */
        if (credentials == null) {
            /**
             * Мгновенная загрузка — это готовый файл, а не обещание.
             *
             * Ответ без кредов и без завершённой фазы значит, что байты залить
             * некуда, а файла нет: пометив такую задачу выполненной, мы теряем
             * свежие посты, которых ещё никто не загружал. Пусть лучше сорвётся.
             */
            val phase = body.file?.phase
            if (phase != PHASE_COMPLETE) {
                val message = "PikPak createFile($name) returned no upload target and " +
                    "phase=$phase (uploadType=${body.uploadType}, resumable=${body.resumable})"

                android.util.Log.w("PikPakDrive", message)
                throw PikPakApiException(message)
            }

            PikPakCreateFileResult.Instant(fileId = body.file?.id)
        } else {
            PikPakCreateFileResult.Resumable(
                fileId = body.file?.id,
                credentials = credentials,
            )
        }
    }

    override suspend fun quota(): Pair<Long, Long>? = withContext(dispatchers.io) {
        val response = api.about()
        val quota = response.body()?.quota ?: return@withContext null

        val limit = quota.limit?.toLongOrNull() ?: return@withContext null
        val usage = quota.usage?.toLongOrNull() ?: return@withContext null
        usage to limit
    }

    private suspend fun findFolder(parentId: String, name: String): String? =
        contents(parentId)[name]?.takeIf { it.kind == KIND_FOLDER }?.id

    /**
     * Содержимое папки, вычитанное один раз за жизнь процесса.
     *
     * Ошибку листинга не глушим: не отличив «папки нет» от «запрос не удался»,
     * клиент попробует создать существующую папку и получит отказ по имени.
     */
    private suspend fun contents(parentId: String): Map<String, FileDto> =
        contentsMutex.withLock {
            folderContents[parentId]?.let { return@withLock it }

            val path = pathByFolderId[parentId]

            /**
             * Слепок из базы вместо полутора сотен запросов подряд.
             *
             * Папка автора на пятнадцать тысяч файлов читается страницами по
             * сотне, и раньше это повторялось после каждого запуска: список жил
             * только в памяти процесса.
             */
            val stored = path?.let { restore(it) }
            if (stored != null) {
                remember(parentId, stored)
                return@withLock stored
            }

            val loaded = fetch(parentId)

            path?.let { persist(it, loaded) }
            remember(parentId, loaded)
            loaded
        }

    private suspend fun fetch(parentId: String): MutableMap<String, FileDto> {
        val loaded = mutableMapOf<String, FileDto>()
        var pageToken: String? = null

        do {
            val response = api.listFiles(
                /** Корень адресуется отсутствием параметра, а не пустым значением. */
                parentId = parentId.takeIf { it.isNotEmpty() },
                pageToken = pageToken,
            )
            val body = response.requireBody("listFiles($parentId)")

            body.files.orEmpty().forEach { file ->
                val name = file.name ?: return@forEach
                if (file.trashed == true) return@forEach
                loaded[name] = file
            }

            pageToken = body.nextPageToken?.takeIf { it.isNotBlank() }
        } while (pageToken != null)

        /** Сколько файлов PikPak реально видит в папке — сверка с очередью. */
        android.util.Log.i(
            "PikPakDrive",
            "folder listing parent=$parentId files=${loaded.size} max=${loaded.keys.maxOrNull()}",
        )

        return loaded
    }

    /** null — слепка нет или он устарел: папку надо перечитать у сервера. */
    private suspend fun restore(path: String): MutableMap<String, FileDto>? {
        val verifiedAt = index.verifiedAtMs(path) ?: return null
        if (System.currentTimeMillis() - verifiedAt > SNAPSHOT_TTL_MS) return null

        val files = index.contents(path)
        if (files.isEmpty()) return null

        android.util.Log.i("PikPakDrive", "folder restored path=$path files=${files.size}")

        return files.associateTo(mutableMapOf()) { file ->
            file.fileName to FileDto(
                id = file.fileId,
                kind = file.kind,
                name = file.fileName,
                size = file.sizeBytes.toString(),
                phase = file.phase,
            )
        }
    }

    private suspend fun persist(path: String, loaded: Map<String, FileDto>) {
        val now = System.currentTimeMillis()

        index.replace(
            remotePath = path,
            nowMs = now,
            files = loaded.values.mapNotNull { file ->
                val name = file.name ?: return@mapNotNull null

                PikPakIndexedFile(
                    remotePath = path,
                    fileName = name,
                    fileId = file.id,
                    sizeBytes = file.size?.toLongOrNull() ?: 0L,
                    kind = file.kind,
                    phase = file.phase,
                    verifiedAtMs = now,
                )
            },
        )
    }

    /**
     * Держит в памяти только последние папки.
     *
     * Слепок живёт в базе, и перечитать его оттуда стоит один запрос. Хранить
     * же разом папки нескольких авторов — это сотни тысяч записей и почти вся
     * куча процесса.
     */
    private fun remember(parentId: String, loaded: MutableMap<String, FileDto>) {
        folderContents[parentId] = loaded

        while (folderContents.size > FOLDERS_IN_MEMORY) {
            val oldest = folderContents.keys.firstOrNull { it != parentId } ?: break
            folderContents.remove(oldest)
        }
    }

    private suspend fun remember(parentId: String, file: FileDto) {
        val name = file.name ?: return

        val path = contentsMutex.withLock {
            folderContents[parentId]?.put(name, file)
            pathByFolderId[parentId]
        } ?: return

        /** Слепок дополняется сразу: иначе он разойдётся с папкой до следующей сверки. */
        index.remember(
            PikPakIndexedFile(
                remotePath = path,
                fileName = name,
                fileId = file.id,
                sizeBytes = file.size?.toLongOrNull() ?: 0L,
                kind = file.kind,
                phase = file.phase,
                verifiedAtMs = System.currentTimeMillis(),
            )
        )
    }

    private suspend fun createFolder(parentId: String, name: String): String {
        val response = api.createFolder(
            CreateFolderRequestDto(name = name, parentId = parentId)
        )
        val body = response.requireBody("createFolder($name)")

        val id = body.file?.id
            ?: throw PikPakApiException("PikPak did not return an id for folder '$name'")

        body.file?.let { remember(parentId, it) }
        return id
    }

    /**
     * Тело ошибки попадает в сообщение: коды PikPak («уже есть файл с таким
     * именем», «нет места») различаются только там, а по одному HTTP-статусу
     * причину не понять.
     */
    private fun <T> Response<T>.requireBody(operation: String): T {
        if (!isSuccessful) {
            val details = runCatching { errorBody()?.string() }
                .getOrNull()
                ?.take(ERROR_BODY_LIMIT)
                .orEmpty()
            val message = "PikPak $operation failed: HTTP ${code()} $details".trim()

            /** Причина у PikPak живёт в теле ответа, а не в статусе: без неё ошибку не разобрать. */
            android.util.Log.w("PikPakDrive", message)

            throw PikPakApiException(message)
        }
        return body() ?: throw PikPakApiException("PikPak $operation returned an empty body")
    }

    private companion object {
        const val ERROR_BODY_LIMIT = 300
        const val PHASE_COMPLETE = "PHASE_TYPE_COMPLETE"
        const val TRASH_BATCH = 100

        /** Сколько папок держится в памяти одновременно. */
        const val FOLDERS_IN_MEMORY = 2

        /**
         * Срок годности слепка папки.
         *
         * Файлы могли удалить из самого PikPak, и заметить это можно только
         * перечитав папку. Сутки — компромисс: чаще незачем, реже рискованно.
         */
        const val SNAPSHOT_TTL_MS = 24L * 60 * 60 * 1_000
    }
}

private fun su.afk.kemonos.pikpak.data.dto.drive.ResumableParamsDto.toCredentialsOrNull(): OssCredentials? {
    val accessKeyId = accessKeyId?.takeIf { it.isNotBlank() } ?: return null
    val accessKeySecret = accessKeySecret?.takeIf { it.isNotBlank() } ?: return null
    val bucket = bucket?.takeIf { it.isNotBlank() } ?: return null
    val endpoint = endpoint?.takeIf { it.isNotBlank() } ?: return null
    val key = key?.takeIf { it.isNotBlank() } ?: return null

    return OssCredentials(
        accessKeyId = accessKeyId,
        accessKeySecret = accessKeySecret,
        securityToken = securityToken.orEmpty(),
        bucket = bucket,
        endpoint = endpoint,
        key = key,
    )
}
