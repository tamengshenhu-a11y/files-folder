package su.afk.kemonos.download.api

import java.io.File

/**
 * Показывает папку готового файла внутри самого приложения (например, в
 * его собственном просмотре файлов), а не в системном файловом менеджере.
 *
 * Не привязан — папку открывает система, как раньше.
 */
interface IDownloadFolderOpener {

    /** @return true, если приложение само показало папку [file]; false — пусть откроет система. */
    fun openFolderOf(file: File): Boolean
}
