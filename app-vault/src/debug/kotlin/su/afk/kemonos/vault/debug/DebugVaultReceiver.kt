package su.afk.kemonos.vault.debug

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import su.afk.kemonos.download.api.IDownloadUtil
import java.io.File
import javax.inject.Inject

/**
 * Debug builds only: drives the download path from adb, as the creator
 * screen and a restart from the list do. The DUMP permission keeps other
 * apps out.
 *
 *   adb shell am broadcast -n su.afk.pfile.vault/su.afk.kemonos.vault.debug.DebugVaultReceiver \
 *     --es url http://127.0.0.1:8765/test.zip --es creator 1234 --es post 1 --es title t --es name test.zip
 *   ... --es action system   (the system downloader into the private staging folder, as 0.1.9 did)
 *   ... --es action files    (lists the staging folder and the outbox)
 *   ... --es action loadbench --es file /data/user/0/su.afk.pfile.vault/files/bench/v.mp4 --ei hogs 4 --ei seconds 6
 *       (busy threads standing for a game, beside encryption as sending does it: at normal and at background priority)
 *   ... --es action thumbbench --es dir /data/local/tmp/bench   (small pictures: the old way against [Thumbs], CPU time)
 *   ... --es action seedtracked --ei count 5000   (finished rows in the tracked list, as weeks of queues leave;
 *       negative ids, so no downloader or finisher ever touches them)
 *   ... --es action site --es url http://127.0.0.1:8765   (the Pawchive site address, as the account screen sets it;
 *       logs the one it replaced)
 *   ... --es action ledger --es urls <url,url,...>   (records files as downloaded; logs how many are recorded)
 *   ... --es action posts --es service fanbox --es creator 123 --es name test   (opens a creator's posts, as the
 *       favourites list does; the app must be on screen)
 *
 * Results go to logcat, tag PfileVaultDebug.
 */
@AndroidEntryPoint
class DebugVaultReceiver : BroadcastReceiver() {

    @Inject lateinit var downloadUtil: IDownloadUtil

    @Inject lateinit var tracked: su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository

    @Inject lateinit var urlPrefs: su.afk.kemonos.preferences.UrlPrefs

    @Inject lateinit var ledger: su.afk.kemonos.pawchive.download.PawFileLedger

    @Inject lateinit var navigation: su.afk.kemonos.navigation.NavigationManager

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        scope.launch {
            try {
                when (intent.getStringExtra("action") ?: "single") {
                    "single" -> single(intent)
                    "system" -> system(context, intent)
                    "files" -> files(context)
                    "thumbbench" -> thumbBench(context, intent)
                    "site" -> {
                        val site = su.afk.kemonos.pawchive.PawSite.SITE
                        Log.i(TAG, "site was ${urlPrefs.siteUrl(site).value}")
                        urlPrefs.setSiteUrl(site, intent.getStringExtra("url").orEmpty())
                        Log.i(TAG, "site now ${urlPrefs.siteUrl(site).value}")
                    }
                    "ledger" -> {
                        intent.getStringExtra("urls").orEmpty().split(',').filter { it.isNotBlank() }.forEach(ledger::record)
                        Log.i(TAG, "ledger ${ledger.size()}")
                    }
                    "posts" -> kotlinx.coroutines.withContext(Dispatchers.Main) {
                        navigation.navigate(
                            su.afk.kemonos.pawchive.PawDestination.Posts(
                                service = intent.getStringExtra("service").orEmpty(),
                                creatorId = intent.getStringExtra("creator").orEmpty(),
                                creatorName = intent.getStringExtra("name").orEmpty(),
                            )
                        )
                        Log.i(TAG, "posts opened")
                    }
                    /** Thousands of writes: past what a receiver may take. */
                    "seedtracked" -> scope.launch { runCatching { seedTracked(intent.getIntExtra("count", 5_000)) }.onFailure { Log.w(TAG, "seedtracked: $it", it) } }
                    /** Longer than a receiver may take: on a thread of its own. */
                    "loadbench" -> Thread { runCatching { loadBench(context, intent) }.onFailure { Log.w(TAG, "loadbench: $it", it) } }.start()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "failed: $t", t)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun seedTracked(count: Int) {
        val now = System.currentTimeMillis()
        repeat(count) { i ->
            tracked.upsert(
                su.afk.kemonos.storage.api.repository.download.TrackedDownload(
                    downloadId = -1_000_000L - i,
                    url = "https://example.invalid/data/seed/$i.jpg",
                    fileName = "seed_$i.jpg",
                    service = "fanbox",
                    creatorName = "seed",
                    postId = (i / 4).toString(),
                    postTitle = "seed post ${i / 4}",
                    createdAtMs = now - i * 1_000L,
                    lastStatus = DownloadManager.STATUS_SUCCESSFUL,
                    lastSeenAtMs = now,
                ),
            )
        }
        Log.i(TAG, "seedtracked: $count rows")
    }

    private suspend fun single(intent: Intent) {
        val url = intent.getStringExtra("url") ?: return
        val id = downloadUtil.enqueueSystemDownload(
            url = url,
            fileName = intent.getStringExtra("name"),
            service = "fanbox",
            creatorName = intent.getStringExtra("creator"),
            postId = intent.getStringExtra("post"),
            postTitle = intent.getStringExtra("title"),
            postIndex = null,
            postPublished = null,
            fileIndex = 1,
        )
        Log.i(TAG, "single: enqueued id=$id")
    }

    /** What 0.1.9 did with the private folder: the system downloader refuses it. */
    private fun system(context: Context, intent: Intent) {
        val url = intent.getStringExtra("url") ?: return
        val target = File(context.noBackupFilesDir, "staging/debug/${intent.getStringExtra("name") ?: "x.bin"}")
        target.parentFile?.mkdirs()
        val manager = context.getSystemService(DownloadManager::class.java)
        val request = DownloadManager.Request(url.toUri()).setDestinationUri(android.net.Uri.fromFile(target))
        val id = manager.enqueue(request)
        Log.i(TAG, "system: enqueued id=$id")
    }

    private fun files(context: Context) {
        listOf("staging", "outbox").forEach { dir ->
            File(context.noBackupFilesDir, dir).walkTopDown().filter { it.isFile }.forEach {
                Log.i(TAG, "$dir: ${it.relativeTo(context.noBackupFilesDir)} ${it.length()} bytes")
            }
        }
    }

    /**
     * CPU time and memory of making the small pictures of every file in
     * `dir`: the way of 0.1.9 (full ARGB decode, a whole video frame scaled
     * after) against [su.afk.kemonos.vault.store.Thumbs] now.
     */
    private suspend fun thumbBench(context: Context, intent: Intent) {
        val dir = File(intent.getStringExtra("dir") ?: return)
        val rounds = intent.getIntExtra("rounds", 3)
        dir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }.forEach { file ->
            repeat(rounds) { round ->
                val oldCpu = android.os.Debug.threadCpuTimeNanos()
                val oldWall = System.nanoTime()
                val oldBytes = oldThumb(file)
                val oldMs = (android.os.Debug.threadCpuTimeNanos() - oldCpu) / 1_000_000
                val oldWallMs = (System.nanoTime() - oldWall) / 1_000_000
                val newWall = System.nanoTime()
                val newCpu = android.os.Debug.threadCpuTimeNanos()
                val newBytes = su.afk.kemonos.vault.store.Thumbs.of(context, file)
                val newMs = (android.os.Debug.threadCpuTimeNanos() - newCpu) / 1_000_000
                val newWallMs = (System.nanoTime() - newWall) / 1_000_000
                Log.i(TAG, "thumb ${file.name} r$round: old cpu=${oldMs}ms wall=${oldWallMs}ms peak=${oldPeak / 1024}KB out=${oldBytes?.size} | new cpu=${newMs}ms wall=${newWallMs}ms out=${newBytes?.size}")
            }
        }
    }

    /**
     * What sending costs a game: [hogs] threads count as fast as they can
     * (the game) for [seconds], alone, then beside encryption of `file` over
     * and over (sending, as [su.afk.kemonos.vault.drive.VaultDriveApi]'s
     * body does it) at normal priority, then at background priority
     * ([su.afk.kemonos.vault.store.DeviceLoad.lowPriority]).
     */
    private fun loadBench(context: Context, intent: Intent) {
        val file = File(intent.getStringExtra("file") ?: return)
        val hogs = intent.getIntExtra("hogs", Runtime.getRuntime().availableProcessors())
        val seconds = intent.getIntExtra("seconds", 6)
        val plan = su.afk.kemonos.vault.crypto.SealedPlan.create(
            su.afk.kemonos.vault.crypto.MasterKey.generate(),
            su.afk.kemonos.vault.crypto.VaultMeta(file.name, file.length(), 0L), null, file.length(),
        )
        /** Encrypted bytes a second at most: a fast network (0: as fast as the CPU goes, like encrypting to a file). */
        val pace = intent.getIntExtra("pace", 0) * 1024L * 1024
        val results = HashMap<String, MutableList<Long>>()
        fun round(label: String, encrypt: Boolean, low: Boolean) {
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val counts = LongArray(hogs)
            val threads = (0 until hogs).map { i ->
                Thread {
                    var n = 0L
                    var x = 1.0
                    while (!stop.get()) { x = x * 1.0000001 + 1e-9; n++ }
                    counts[i] = n + (if (x < 0) 1 else 0)
                }.apply { start() }
            }
            var bytes = 0L
            val sender = if (encrypt) Thread {
                val sink = object : java.io.OutputStream() {
                    override fun write(b: Int) {}
                    override fun write(b: ByteArray, off: Int, len: Int) {}
                }
                java.io.RandomAccessFile(file, "r").use { raf ->
                    val run = {
                        val started = System.nanoTime()
                        while (!stop.get()) {
                            plan.writeRange(raf, 0, plan.cipherSize, sink) { n ->
                                bytes += n
                                if (pace > 0) {
                                    val due = bytes * 1_000_000_000L / pace - (System.nanoTime() - started)
                                    if (due > 0) Thread.sleep(due / 1_000_000, (due % 1_000_000).toInt())
                                }
                                if (stop.get()) throw java.io.InterruptedIOException()
                            }
                        }
                    }
                    runCatching { if (low) su.afk.kemonos.vault.store.DeviceLoad.lowPriority(run) else run() }
                }
            }.apply { start() } else null
            Thread.sleep(seconds * 1000L)
            stop.set(true)
            threads.forEach { it.join() }
            sender?.join()
            Log.i(TAG, "load $label: game=${counts.sum() / 1_000_000}M ops, encrypted=${bytes / (1024 * 1024) / seconds} MB/s")
            results.getOrPut(label) { ArrayList() } += counts.sum() / 1_000_000
        }
        round("warm-up", encrypt = false, low = false)
        results.clear()
        repeat(intent.getIntExtra("cycles", 3)) {
            round("alone", encrypt = false, low = false)
            round("normal", encrypt = true, low = false)
            round("background", encrypt = true, low = true)
        }
        val alone = results["alone"]!!.average()
        listOf("normal", "background").forEach { k ->
            Log.i(TAG, "load summary pace=${pace / 1048576}MB/s hogs=$hogs: game with sending at $k priority = ${"%.1f".format(results[k]!!.average() * 100 / alone)} % of game alone")
        }
    }

    private var oldPeak = 0L

    /** 0.1.9's Thumbs, kept here only to compare. */
    private fun oldThumb(file: File): ByteArray? {
        val size = su.afk.kemonos.vault.store.Thumbs.SIZE
        val bitmap: android.graphics.Bitmap = if (file.name.endsWith(".mp4")) {
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(file.path)
                r.getFrameAtTime(1_000_000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            } finally { r.release() }
        } else {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
            android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        }
        oldPeak = bitmap.allocationByteCount.toLong()
        val ratio = size.toFloat() / maxOf(bitmap.width, bitmap.height)
        val out = if (ratio < 1f) android.graphics.Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt(), (bitmap.height * ratio).toInt(), true) else bitmap
        val bytes = java.io.ByteArrayOutputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it); it.toByteArray() }
        bitmap.recycle(); out.recycle()
        return bytes
    }

    private companion object {
        const val TAG = "PfileVaultDebug"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
