package su.afk.kemonos.download.domain.usecase

import android.app.DownloadManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.download.domain.model.DownloadManagerSnapshot
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import su.afk.kemonos.utils.DispatcherProvider
import kotlin.coroutines.CoroutineContext

/** Batches reach the downloader as places free up, not all at once. */
internal class DownloadFeederTest {

    private class Store : ITrackedDownloadsRepository {
        val items = MutableStateFlow<List<TrackedDownload>>(emptyList())
        override fun observeAll(): Flow<List<TrackedDownload>> = items
        override suspend fun upsert(item: TrackedDownload) {
            items.value = items.value.filterNot { it.downloadId == item.downloadId } + item
        }
        override suspend fun delete(downloadId: Long) {
            items.value = items.value.filterNot { it.downloadId == downloadId }
        }
        override suspend fun clearCache() = Unit
        override suspend fun updateRuntimeState(
            downloadId: Long,
            lastStatus: Int?,
            lastReason: Int?,
            lastErrorLabel: String?,
            lastSeenAtMs: Long?,
        ) {
            items.value = items.value.map {
                if (it.downloadId != downloadId) it
                else it.copy(lastStatus = lastStatus, lastReason = lastReason, lastErrorLabel = lastErrorLabel, lastSeenAtMs = lastSeenAtMs)
            }
        }
    }

    /** The downloader with [room] free places; each file handed over takes one. */
    private class Loader(var room: Int, private val store: Store) : IDownloadUtil {
        val handed = mutableListOf<String>()
        var rejected: String? = null
        private var nextId = 1_000L

        override suspend fun hasRoomNow(): Boolean = room > 0
        override suspend fun awaitDownloadSlot() = Unit
        override suspend fun enqueueSystemDownload(
            url: String,
            fileName: String?,
            service: String?,
            creatorName: String?,
            postId: String?,
            postTitle: String?,
            postIndex: Int?,
            postPublished: String?,
            fileIndex: Int,
            overrideName: String?,
        ): Long {
            if (url == rejected) throw IllegalArgumentException("not a downloadable link")
            room--
            handed += url
            val id = nextId++
            store.upsert(TrackedDownload(downloadId = id, url = url, fileName = overrideName, service = service,
                creatorName = creatorName, postId = postId, postTitle = postTitle, createdAtMs = 0L))
            return id
        }
        override suspend fun isAlreadyOnDisk(
            url: String, fileName: String?, service: String?, creatorName: String?, postId: String?,
            postTitle: String?, postIndex: Int?, postPublished: String?, fileIndex: Int, overrideName: String?,
        ): Boolean = false
    }

    private object NoLoaderRows : DownloadManagerDataSource {
        override suspend fun querySnapshots(ids: List<Long>): Map<Long, DownloadManagerSnapshot> = emptyMap()
        override suspend fun remove(id: Long): Int = 1
    }

    /** Background kicks never run here: each test feeds by hand. */
    private object Never : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private val dispatchers = object : DispatcherProvider {
        override val io: CoroutineDispatcher = Never
        override val default: CoroutineDispatcher = Never
        override val main: CoroutineDispatcher = Never
        override val mainImmediate: CoroutineDispatcher = Never
    }

    private fun failed(id: Long, url: String) = TrackedDownload(
        downloadId = id, url = url, fileName = "f$id.png", service = "fanbox", creatorName = "c",
        postId = "1", postTitle = "t", createdAtMs = id, lastStatus = DownloadManager.STATUS_FAILED,
    )

    private fun setUp(room: Int): Triple<Store, Loader, DownloadFeeder> {
        val store = Store()
        val loader = Loader(room, store)
        val feeder = DownloadFeeder(store, RestartDownloadUseCase(NoLoaderRows, loader, store), loader, dispatchers)
        return Triple(store, loader, feeder)
    }

    @Test
    fun restartAllHandsFilesOverOnlyAsPlacesFreeUp() = runBlocking {
        val (store, loader, feeder) = setUp(room = 5)
        store.items.value = (1L..7L).map { failed(it, "u$it") }

        feeder.restartLater(store.items.value)
        assertEquals("seven wait, none handed over yet", 7, feeder.waitingCount())

        assertEquals(5, feeder.feed())
        assertEquals(listOf("u1", "u2", "u3", "u4", "u5"), loader.handed)
        assertEquals(2, feeder.waitingCount())

        /** Two downloads finished. */
        loader.room = 2
        assertEquals(2, feeder.feed())
        assertEquals(listOf("u1", "u2", "u3", "u4", "u5", "u6", "u7"), loader.handed)
        assertEquals(0, feeder.waitingCount())
        assertTrue("the old rows are replaced by the new downloads", store.items.value.all { it.downloadId >= 1_000L })
    }

    @Test
    fun stoppedEntriesAreNotHandedOver() = runBlocking {
        val (store, loader, feeder) = setUp(room = 5)
        store.items.value = listOf(failed(1, "u1"), failed(2, "u2"))
        feeder.restartLater(store.items.value)

        StopDownloadUseCase(NoLoaderRows, store)(1L)

        assertEquals(1, feeder.feed())
        assertEquals(listOf("u2"), loader.handed)
    }

    @Test
    fun anEntryTheDownloaderRejectsDoesNotHoldUpTheRest() = runBlocking {
        val (store, loader, feeder) = setUp(room = 5)
        store.items.value = listOf(failed(1, "bad"), failed(2, "u2"))
        loader.rejected = "bad"
        feeder.restartLater(store.items.value)

        assertEquals(1, feeder.feed())
        assertEquals(listOf("u2"), loader.handed)
        val bad = store.items.value.single { it.url == "bad" }
        assertEquals(DownloadManager.STATUS_FAILED, bad.lastStatus)
        assertEquals(0, feeder.waitingCount())
    }
}
