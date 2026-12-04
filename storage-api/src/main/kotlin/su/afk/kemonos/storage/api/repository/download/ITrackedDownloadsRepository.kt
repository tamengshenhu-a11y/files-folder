package su.afk.kemonos.storage.api.repository.download

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first

interface ITrackedDownloadsRepository {
    fun observeAll(): Flow<List<TrackedDownload>>

    /**
     * The rows among [ids]. The table keeps thousands of rows for weeks, and
     * this is asked for a few at a time (every second and a half while
     * something downloads), so it must not read them all.
     */
    suspend fun byIds(ids: Collection<Long>): List<TrackedDownload> {
        if (ids.isEmpty()) return emptyList()
        val wanted = ids.toHashSet()
        return observeAll().first().filter { it.downloadId in wanted }
    }

    /** The rows with this note, for example the ones waiting for a free slot. */
    suspend fun withErrorLabel(label: String): List<TrackedDownload> =
        observeAll().first().filter { it.lastErrorLabel == label }

    /**
     * Emits once at once, then each time a row is added, changed or removed
     * (without reading the rows), so a quiet poller can sleep until then.
     */
    fun changes(): Flow<Unit> = emptyFlow()

    suspend fun upsert(item: TrackedDownload)

    suspend fun delete(downloadId: Long)

    suspend fun clearCache()

    suspend fun updateRuntimeState(
        downloadId: Long,
        lastStatus: Int?,
        lastReason: Int?,
        lastErrorLabel: String?,
        lastSeenAtMs: Long?,
    )
}
