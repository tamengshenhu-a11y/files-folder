package su.afk.kemonos.pawchive.download

import androidx.work.Data

/**
 * Что поставить в фоновую очередь.
 *
 * Имя работы включает автора, пост и набор типов: повтор того же нажатия не
 * плодит вторую очередь, а другой набор типов может идти следом.
 */
data class PawDownloadRequest(
    val service: String,
    val creatorId: String,
    val creatorName: String,
    val postId: String?,
    val kinds: Set<PawFileKind>,
    val snapshotPath: String? = null,
    val runToken: Int = 0,
) {
    fun uniqueName(): String = listOf(
        "paw",
        service,
        creatorId,
        postId ?: "all",
        kinds.map { it.name }.sorted().joinToString("-"),
    ).joinToString(":")

    fun toWorkData(): Data = Data.Builder()
        .putString(KEY_SERVICE, service)
        .putString(KEY_CREATOR_ID, creatorId)
        .putString(KEY_CREATOR_NAME, creatorName)
        .putString(KEY_POST_ID, postId.orEmpty())
        .putString(KEY_KINDS, kinds.joinToString(",") { it.name })
        .putString(KEY_SNAPSHOT, snapshotPath.orEmpty())
        .putInt(KEY_RUN_TOKEN, runToken)
        .build()

    companion object {
        private const val KEY_SERVICE = "service"
        private const val KEY_CREATOR_ID = "creatorId"
        private const val KEY_CREATOR_NAME = "creatorName"
        private const val KEY_POST_ID = "postId"
        private const val KEY_KINDS = "kinds"
        private const val KEY_SNAPSHOT = "snapshot"
        private const val KEY_RUN_TOKEN = "runToken"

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
            )
        }
    }
}
