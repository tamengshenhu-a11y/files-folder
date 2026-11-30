package su.afk.kemonos.pawchive.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

/**
 * Папка приложения на общем накопителе, на уровень выше Downloads.
 *
 * На Android 10 и новее писать туда можно только с доступом ко всем файлам.
 * Пока его нет, файлы остаются в `Downloads/<корень>/` — туда системный
 * загрузчик умеет класть их и без этого разрешения.
 */
object PawStorage {

    fun sharedRoot(rootName: String = PawSiteName.ROOT): File =
        File(Environment.getExternalStorageDirectory(), safeRoot(rootName))

    fun downloadsRoot(rootName: String = PawSiteName.ROOT): File =
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            safeRoot(rootName),
        )

    fun canWriteSharedRoot(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q ->
            Environment.isExternalStorageLegacy() || Environment.isExternalStorageManager()
        else -> true
    }

    fun manageAccessIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    /**
     * Переносит уже скачанное из Downloads в папку уровнем выше.
     *
     * @return сколько файлов переехало.
     */
    fun moveExistingFromDownloads(rootName: String = PawSiteName.ROOT): Int {
        if (!canWriteSharedRoot()) return 0
        val from = downloadsRoot(rootName)
        val into = sharedRoot(rootName)
        if (!from.isDirectory) return 0
        var moved = 0
        from.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = file.relativeTo(from).path
            val dest = File(into, relative)
            if (dest.isFile && dest.length() > 0L) {
                file.delete()
                return@forEach
            }
            dest.parentFile?.mkdirs()
            if (file.renameTo(dest) || file.copyTo(dest, overwrite = true).let { file.delete(); dest.isFile }) {
                moved++
            }
        }
        return moved
    }

    private fun safeRoot(rootName: String): String =
        rootName.trim().ifBlank { PawSiteName.ROOT }.replace(Regex("""[\\/:*?"<>|]"""), "_")
}

object PawSiteName {
    const val ROOT = "KemonosPawchive"
}
