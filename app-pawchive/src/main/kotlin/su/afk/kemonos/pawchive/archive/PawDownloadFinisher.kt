package su.afk.kemonos.pawchive.archive

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.pawchive.storage.pathAboveDownloads
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Дожидается системных загрузок, переносит их на уровень выше Downloads
 * и распаковывает архивы.
 */
@Singleton
class PawDownloadFinisher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val tracked: ITrackedDownloadsRepository,
    private val settings: PawSettingsStore,
) {

    suspend fun settle(
        downloadIds: List<Long>,
        textsByPost: Map<String, String>,
        stillCurrent: () -> Boolean = { true },
    ): Int {
        if (downloadIds.isEmpty()) return 0
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val waiting = downloadIds.toMutableSet()
        val missing = mutableMapOf<Long, Int>()
        var passwordNeeded = 0
        var spins = 0
        while (waiting.isNotEmpty() && spins < MAX_SPINS) {
            if (!stillCurrent()) return passwordNeeded
            val finished = mutableListOf<Long>()
            for (id in waiting) {
                val row = query(manager, id)
                if (row == null) {
                    val seen = missing.getOrDefault(id, 0) + 1
                    missing[id] = seen
                    if (seen >= MISSING_LIMIT) finished += id
                    continue
                }
                missing.remove(id)
                when (row.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        val file = relocate(row.localFile) ?: row.localFile
                        if (file != null && finishFile(id, file, textsByPost)) passwordNeeded++
                        finished += id
                    }
                    DownloadManager.STATUS_FAILED -> finished += id
                }
            }
            waiting.removeAll(finished.toSet())
            if (waiting.isEmpty()) break
            delay(POLL_MS)
            spins++
        }
        return passwordNeeded
    }

    suspend fun retryPassword(downloadId: Long, password: String): Boolean {
        val note = tracked.observeAll().first()
            .firstOrNull { it.downloadId == downloadId }
            ?.lastErrorLabel
            ?: return false
        val path = note.removePrefix(PASSWORD_PREFIX).trim()
        val archive = File(path)
        if (!archive.isFile) return false
        val outcome = PawArchiveExtractor.extract(
            archive = archive,
            texts = emptyList(),
            deleteArchive = settings.read().deleteArchiveAfterExtract,
            extraPasswords = listOf(password),
        )
        if (outcome is ExtractOutcome.Extracted) {
            tracked.updateRuntimeState(downloadId, null, null, null, System.currentTimeMillis())
            return true
        }
        return false
    }

    private suspend fun finishFile(id: Long, file: File, textsByPost: Map<String, String>): Boolean {
        val item = tracked.observeAll().first().firstOrNull { it.downloadId == id }
        val texts = listOfNotNull(item?.postTitle, item?.postId?.let(textsByPost::get))
        return when (val outcome = PawArchiveExtractor.extract(file, texts, settings.read().deleteArchiveAfterExtract)) {
            is ExtractOutcome.PasswordNeeded -> {
                tracked.updateRuntimeState(
                    downloadId = id,
                    lastStatus = DownloadManager.STATUS_SUCCESSFUL,
                    lastReason = null,
                    lastErrorLabel = PASSWORD_PREFIX + file.absolutePath,
                    lastSeenAtMs = System.currentTimeMillis(),
                )
                true
            }
            else -> false
        }
    }

    private fun relocate(source: File?): File? {
        if (source == null || !source.isFile) return source
        if (!PawStorage.canWriteSharedRoot()) return source
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val relative = runCatching { source.canonicalFile.relativeTo(downloads.canonicalFile).path }.getOrNull()
            ?: return source
        val rootName = relative.replace('\\', '/').substringBefore('/').trim()
        val rest = pathAboveDownloads(relative, rootName) ?: return source
        val dest = File(PawStorage.sharedRoot(rootName), rest)
        if (dest.absolutePath == source.absolutePath) return source
        dest.parentFile?.mkdirs()
        val moved = source.renameTo(dest) || runCatching {
            source.copyTo(dest, overwrite = true)
            source.delete()
            dest.isFile
        }.getOrDefault(false)
        return if (moved) dest else source
    }

    private fun query(manager: DownloadManager, id: Long): Row? {
        val cursor = manager.query(DownloadManager.Query().setFilterById(id)) ?: return null
        cursor.use {
            if (!it.moveToFirst()) return null
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val local = it.getString(it.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
            val file = local?.let { uri ->
                runCatching { File(android.net.Uri.parse(uri).path ?: return@runCatching null) }.getOrNull()
            }
            return Row(status, file)
        }
    }

    private data class Row(val status: Int, val localFile: File?)

    companion object {
        const val PASSWORD_PREFIX = "password-needed:"
        private const val POLL_MS = 2_000L
        private const val MAX_SPINS = 4_000
        private const val MISSING_LIMIT = 5
    }
}
