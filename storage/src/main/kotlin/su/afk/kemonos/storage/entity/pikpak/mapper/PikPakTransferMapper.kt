package su.afk.kemonos.storage.entity.pikpak.mapper

import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import su.afk.kemonos.storage.entity.pikpak.PikPakTransferEntity
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class PikPakTransferMapper @Inject constructor() {

    fun toDomain(entity: PikPakTransferEntity): PikPakTransfer = PikPakTransfer(
        id = entity.id,
        sourceUrl = entity.sourceUrl,
        fileName = entity.fileName,
        remotePath = entity.remotePath,
        site = entity.site,
        service = entity.service,
        creatorName = entity.creatorName,
        postId = entity.postId,
        postTitle = entity.postTitle,
        status = entity.status.toStatus(),
        localUri = entity.localUri,
        sizeBytes = entity.sizeBytes,
        progressBytes = entity.progressBytes,
        gcid = entity.gcid,
        remoteFileId = entity.remoteFileId,
        instantUpload = entity.instantUpload,
        errorMessage = entity.errorMessage,
        attempt = entity.attempt,
        createdAtMs = entity.createdAtMs,
        updatedAtMs = entity.updatedAtMs,
    )

    fun toEntity(domain: PikPakTransfer): PikPakTransferEntity = PikPakTransferEntity(
        id = domain.id,
        sourceUrl = domain.sourceUrl,
        fileName = domain.fileName,
        remotePath = domain.remotePath,
        site = domain.site,
        service = domain.service,
        creatorName = domain.creatorName,
        postId = domain.postId,
        postTitle = domain.postTitle,
        status = domain.status.name,
        localUri = domain.localUri,
        sizeBytes = domain.sizeBytes,
        progressBytes = domain.progressBytes,
        gcid = domain.gcid,
        remoteFileId = domain.remoteFileId,
        instantUpload = domain.instantUpload,
        errorMessage = domain.errorMessage,
        attempt = domain.attempt,
        createdAtMs = domain.createdAtMs,
        updatedAtMs = domain.updatedAtMs,
    )

    /** Неизвестное значение из БД трактуем как провал, а не роняем чтение списка. */
    private fun String.toStatus(): PikPakTransferStatus =
        runCatching { PikPakTransferStatus.valueOf(this) }
            .getOrDefault(PikPakTransferStatus.FAILED)
}
