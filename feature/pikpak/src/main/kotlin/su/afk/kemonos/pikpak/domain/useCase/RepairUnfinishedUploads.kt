package su.afk.kemonos.pikpak.domain.useCase

import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import su.afk.kemonos.storage.api.repository.pikpak.PikPakTransferStatus
import javax.inject.Inject

/** Сколько записей оказалось пустыми и было убрано. */
internal data class RepairResult(
    val checkedFolders: Int,
    val removed: Int,
)

/**
 * Возвращает к жизни файлы, которые числятся загруженными, но в облаке
 * остались пустыми записями.
 *
 * Повторить сам перенос нельзя: исходником задачи служит распакованная копия
 * в кэше, а её удаляют сразу после загрузки. Поэтому задача убирается из
 * очереди целиком — и следующая массовая загрузка автора скачает пост заново
 * и создаст её снова.
 */
internal class RepairUnfinishedUploads @Inject constructor(
    private val transfers: IPikPakTransfersRepository,
    private val drive: IPikPakDriveRepository,
) {

    suspend operator fun invoke(items: List<su.afk.kemonos.storage.api.repository.pikpak.PikPakTransfer>): RepairResult {
        val done = items.filter { it.status == PikPakTransferStatus.DONE }
        var removed = 0
        var folders = 0

        done.groupBy { it.remotePath }.forEach { (path, group) ->
            val parentId = drive.findFolderPath(path) ?: return@forEach
            folders++

            val unfinished = drive.unfinishedFiles(parentId)
            if (unfinished.isEmpty()) return@forEach

            /** Пустая запись занимает имя: без неё загрузка упрётся в дубль. */
            drive.trash(parentId, unfinished.map { it.id })

            val names = unfinished.mapTo(mutableSetOf()) { it.name }
            group.filter { it.fileName in names }.forEach { transfer ->
                transfers.delete(transfer.id)
                removed++
            }

            android.util.Log.i(
                "PikPakDrive",
                "repair path=$path removed=${unfinished.size}",
            )
        }

        return RepairResult(checkedFolders = folders, removed = removed)
    }
}
