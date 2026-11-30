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
     * Куда в итоге ложатся файлы: папка приложения рядом с Downloads или,
     * при [atStorageRoot], сам корень памяти.
     */
    fun finalRoot(rootName: String = PawSiteName.ROOT, atStorageRoot: Boolean = false): File =
        if (atStorageRoot) Environment.getExternalStorageDirectory() else sharedRoot(rootName)

    /**
     * Переносит уже скачанное из Downloads в итоговую папку.
     *
     * @return сколько файлов переехало.
     */
    fun moveExistingFromDownloads(rootName: String = PawSiteName.ROOT, atStorageRoot: Boolean = false): Int {
        if (!canWriteSharedRoot()) return 0
        val from = downloadsRoot(rootName)
        val into = finalRoot(rootName, atStorageRoot)
        if (!from.isDirectory) return 0
        var moved = 0
        from.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = file.relativeTo(from).path
            if (moveWithoutOverwrite(file, File(into, relative)) != null) moved++
        }
        return moved
    }

    /**
     * Переносит файл, ничего не затирая.
     *
     * Такой же файл (того же размера) уже на месте — это повтор, лишняя копия
     * удаляется. Другой файл с тем же именем остаётся, а переносимый получает
     * имя «name (2).ext»: в корне памяти лежат и чужие файлы пользователя.
     *
     * @return итоговый файл, или null, если перенести не удалось.
     */
    fun moveWithoutOverwrite(source: File, wanted: File): File? {
        if (!source.isFile) return null
        if (wanted.absolutePath == source.absolutePath) return source
        if (wanted.isFile && wanted.length() == source.length()) {
            source.delete()
            return wanted
        }
        val dest = if (wanted.exists()) freeName(wanted) else wanted
        dest.parentFile?.mkdirs()
        if (source.renameTo(dest)) return dest
        return runCatching {
            source.copyTo(dest, overwrite = false)
            source.delete()
            dest
        }.getOrNull()
    }

    private fun freeName(wanted: File): File {
        val dot = wanted.name.lastIndexOf('.')
        val base = if (dot > 0) wanted.name.substring(0, dot) else wanted.name
        val ext = if (dot > 0) wanted.name.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = File(wanted.parentFile, "$base ($n)$ext")
            if (!candidate.exists()) return candidate
            n++
        }
    }

    private fun safeRoot(rootName: String): String =
        rootName.trim().ifBlank { PawSiteName.ROOT }.replace(Regex("""[\\/:*?"<>|]"""), "_")
}

object PawSiteName {
    const val ROOT = "KemonosPawchive"
}
