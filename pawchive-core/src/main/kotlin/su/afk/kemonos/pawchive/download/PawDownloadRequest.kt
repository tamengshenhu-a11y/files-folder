package su.afk.kemonos.pawchive.download

import androidx.work.Data
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Что поставить в фоновую очередь.
 *
 * Имя работы включает автора, пост и набор типов: повтор того же нажатия не
 * плодит вторую очередь, а другой набор типов может идти следом.
 */
@Serializable
data class PawDownloadRequest(
    val service: String,
    val creatorId: String,
    val creatorName: String,
    val postId: String?,
    val kinds: Set<PawFileKind>,
    val snapshotPath: String? = null,
    val runToken: Int = 0,
    /** Выбранные вручную посты (PawPostHandoff.saveMany). Тогда [postId] пуст. */
    val batchPath: String? = null,
    /**
     * Ссылки Drive, по которым человек решил, какой учётной записью их качать
     * ([su.afk.kemonos.pawchive.drive.PawDriveDownloads.saveRetry]). Тогда очередь
     * качает только их, без постов.
     */
    val drivePath: String? = null,
) {
    fun uniqueName(): String = listOf(
        "paw",
        service,
        creatorId,
        postId
            ?: batchPath?.let { "batch-" + it.hashCode().toUInt().toString(16) }
            ?: drivePath?.let { "drive-" + it.hashCode().toUInt().toString(16) }
            ?: "all",
        kinds.map { it.name }.sorted().joinToString("-"),
    ).joinToString(":")

    /** Строкой — для записи о начатых очередях ([PawDownloadScheduler.restartInterrupted]). */
    fun encode(): String = JSON.encodeToString(serializer(), this)

    fun toWorkData(): Data = Data.Builder()
        .putString(KEY_SERVICE, service)
        .putString(KEY_CREATOR_ID, creatorId)
        .putString(KEY_CREATOR_NAME, creatorName)
        .putString(KEY_POST_ID, postId.orEmpty())
        .putString(KEY_KINDS, kinds.joinToString(",") { it.name })
        .putString(KEY_SNAPSHOT, snapshotPath.orEmpty())
        .putInt(KEY_RUN_TOKEN, runToken)
        .putString(KEY_BATCH, batchPath.orEmpty())
        .putString(KEY_DRIVE, drivePath.orEmpty())
        .build()

    companion object {
        private const val KEY_SERVICE = "service"
        private const val KEY_CREATOR_ID = "creatorId"
        private const val KEY_CREATOR_NAME = "creatorName"
        private const val KEY_POST_ID = "postId"
        private const val KEY_KINDS = "kinds"
        private const val KEY_SNAPSHOT = "snapshot"
        private const val KEY_RUN_TOKEN = "runToken"
        private const val KEY_BATCH = "batch"
        private const val KEY_DRIVE = "drive"

        private val JSON = Json { ignoreUnknownKeys = true }

        fun decode(text: String): PawDownloadRequest? =
            runCatching { JSON.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.kinds.isNotEmpty() }

        fun from(data: Data): PawDownloadRequest? {
            val service = data.getString(KEY_SERVICE)?.takeIf { it.isNotBlank() } ?: return null
            val creatorId = data.getString(KEY_CREATOR_ID)?.takeIf { it.isNotBlank() } ?: return null
            val creatorName = data.getString(KEY_CREATOR_NAME).orEmpty().ifBlank { creatorId }
            val postId = data.getString(KEY_POST_ID)?.takeIf { it.isNotBlank() }
            val kinds = data.getString(KEY_KINDS).orEmpty()
                .split(',')
                .mapNotNull { token -> runCatching { PawFileKind.valueOf(token) }.getOrNull() }
                .toSet()

            if (kinds.isEmpty()) return null

            return PawDownloadRequest(
                service = service,
                creatorId = creatorId,
                creatorName = creatorName,
                postId = postId,
                kinds = kinds,
                snapshotPath = data.getString(KEY_SNAPSHOT)?.takeIf { it.isNotBlank() },
                runToken = data.getInt(KEY_RUN_TOKEN, 0),
                batchPath = data.getString(KEY_BATCH)?.takeIf { it.isNotBlank() },
                drivePath = data.getString(KEY_DRIVE)?.takeIf { it.isNotBlank() },
            )
        }
    }
}
