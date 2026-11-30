package su.afk.kemonos.storage.repository.pikpak

import su.afk.kemonos.storage.api.repository.pikpak.IPikPakIndexRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakIndexedFile
import su.afk.kemonos.storage.entity.pikpak.PikPakIndexEntity
import su.afk.kemonos.storage.entity.pikpak.dao.PikPakIndexDao
import javax.inject.Inject

internal class PikPakIndexRepository @Inject constructor(
    private val dao: PikPakIndexDao,
) : IPikPakIndexRepository {

    override suspend fun contents(remotePath: String): List<PikPakIndexedFile> =
        dao.contents(remotePath).map(::toDomain)

    override suspend fun file(remotePath: String, fileName: String): PikPakIndexedFile? =
        dao.file(remotePath, fileName)?.let(::toDomain)

    override suspend fun count(remotePath: String): Int = dao.count(remotePath)

    override suspend fun packedArchivesWithPrefix(
        remotePath: String,
        prefix: String,
    ): List<PikPakIndexedFile> =
        dao.packedArchivesWithPrefix(
            remotePath = remotePath,
            prefix = prefix.escapedForLike(),
            folderKind = KIND_FOLDER,
        ).map(::toDomain)

    override suspend fun packedArchiveNames(remotePath: String): List<String> =
        dao.packedArchiveNames(remotePath = remotePath, folderKind = KIND_FOLDER)

    override suspend fun verifiedAtMs(remotePath: String): Long? = dao.verifiedAtMs(remotePath)

    override suspend fun replace(remotePath: String, files: List<PikPakIndexedFile>, nowMs: Long) {
        dao.replace(remotePath, files.map { toEntity(it, nowMs) }, nowMs)
    }

    override suspend fun remember(file: PikPakIndexedFile) {
        dao.upsert(toEntity(file, file.verifiedAtMs))
    }

    override suspend fun countWithPrefix(remotePath: String, prefix: String): Int =
        dao.countWithPrefix(remotePath, prefix.escapedForLike())

    override suspend fun namesWithPrefix(remotePath: String, prefix: String): List<String> =
        dao.namesWithPrefix(
            remotePath = remotePath,
            prefix = prefix.escapedForLike(),
            folderKind = KIND_FOLDER,
            completePhase = PHASE_COMPLETE,
        )

    override suspend fun markMissing(remotePath: String, fileName: String) =
        dao.markMissing(
            remotePath = remotePath,
            fileName = fileName,
            nowMs = System.currentTimeMillis(),
        )

    override suspend fun forget(remotePath: String) = dao.forget(remotePath)

    private fun toDomain(entity: PikPakIndexEntity) = PikPakIndexedFile(
        remotePath = entity.remotePath,
        fileName = entity.fileName,
        fileId = entity.fileId,
        sizeBytes = entity.sizeBytes,
        kind = entity.kind,
        phase = entity.phase,
        verifiedAtMs = entity.verifiedAtMs,
        deletedAtMs = entity.deletedAtMs,
    )

    private fun toEntity(file: PikPakIndexedFile, nowMs: Long) = PikPakIndexEntity(
        remotePath = file.remotePath,
        fileName = file.fileName,
        fileId = file.fileId,
        sizeBytes = file.sizeBytes,
        kind = file.kind,
        phase = file.phase,
        verifiedAtMs = nowMs,
        /** Пришедший от сервера файл на месте — прежняя пометка о пропаже снимается. */
        deletedAtMs = null,
    )
}

/** Значения, которыми PikPak размечает записи в папке. */
private const val KIND_FOLDER = "drive#folder"
private const val PHASE_COMPLETE = "PHASE_TYPE_COMPLETE"

/**
 * Готовит начало имени к сравнению через LIKE.
 *
 * В именах файлов подчёркиваний полно — они разделяют номер поста, дату и
 * заголовок, — а для LIKE подчёркивание значит «любой символ». Без экранирования
 * начало имени одного поста совпадало бы с именами другого, и пост, который на
 * самом деле не выгружен, мог оказаться пропущенным как уже лежащий в облаке.
 */
private fun String.escapedForLike(): String =
    replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
