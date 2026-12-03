package su.afk.kemonos.browseextract.debug

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.WorkManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.domain.models.post.CommentDomain
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.pawchive.archive.PawDownloadFinisher
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawDownloadScheduler
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.PawFileLedger
import su.afk.kemonos.pawchive.download.PawPostHandoff
import su.afk.kemonos.pawchive.download.PawSweeper
import su.afk.kemonos.preferences.UrlPrefs
import su.afk.kemonos.storage.api.repository.comments.IStoreCommentsRepository
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Debug builds only: drives the real download path from adb without a
 * Pawchive account. The DUMP permission keeps other apps out.
 *
 * One file — the system downloader into the private staging folder, the
 * finisher's move into the save folder, unpacking and the duplicate record:
 *
 *   adb shell am broadcast -n su.afk.kemonos.browseextract/.debug.DebugDownloadReceiver \
 *     --es url http://127.0.0.1:8765/pic.png --es creator c --es post 1 --es title t --es name pic.png --ei index 1
 *   (add --ez nowait true and nobody waits for it, like a download restarted from the list)
 *
 * A whole queue through the real worker (posts handed over as a selection, so
 * nothing is fetched from the source): file links go to `base` while it runs,
 * and `restore` puts the file host setting back. `zippass` adds a locked zip
 * per post whose password is written only in the post.
 *
 *   ... --es action batch --es base http://127.0.0.1:8765 --ei posts 4 --ei files 5 --es seed s1 [--es zippass pw]
 *   ... --es action status        (logs every tracked download, the queue works and the unpack record)
 *   ... --es action forget --es creator dbgupdate   (drops that creator's rows from the list)
 *   ... --es action journal --es path /sdcard/Pawchiv/c/1/x.zip   (as if killed while unpacking it)
 *   ... --es action restore
 */
@AndroidEntryPoint
class DebugDownloadReceiver : BroadcastReceiver() {

    @Inject lateinit var downloadUtil: IDownloadUtil
    @Inject lateinit var finisher: PawDownloadFinisher
    @Inject lateinit var ledger: PawFileLedger
    @Inject lateinit var urlPrefs: UrlPrefs
    @Inject lateinit var handoff: PawPostHandoff
    @Inject lateinit var scheduler: PawDownloadScheduler
    @Inject lateinit var tracked: ITrackedDownloadsRepository
    @Inject lateinit var comments: IStoreCommentsRepository
    @Inject lateinit var rowsOf: su.afk.kemonos.download.api.IDownloadRows
    @Inject lateinit var driveAccounts: su.afk.kemonos.pawchive.drive.DriveAccountStore
    @Inject lateinit var drivePending: su.afk.kemonos.pawchive.drive.DrivePendingStore
    @Inject lateinit var driveTokens: su.afk.kemonos.browseextract.drive.GoogleDriveTokens
    @Inject lateinit var pawPosts: su.afk.kemonos.pawchive.posts.PawPostsRepository
    @Inject lateinit var driveClients: su.afk.kemonos.pawchive.drive.DriveClients
    @Inject lateinit var pawDrive: su.afk.kemonos.pawchive.drive.PawDriveDownloads
    @Inject lateinit var navigationManager: su.afk.kemonos.navigation.NavigationManager

    private val noComment = CommentDomain(
        id = "0",
        commenter = "0",
        commenter_name = null,
        content = "テスト用のコメント",
        published = "2026-11-29T10:00:00",
        revisions = emptyList(),
    )

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        scope.launch {
            try {
                when (intent.getStringExtra("action")) {
                    "batch" -> batch(context, intent)
                    "status" -> status(context)
                    "forget" -> forget(context, intent.getStringExtra("creator") ?: DEFAULT_CREATOR)
                    "restore" -> restore(context)
                    "journal" -> journal(context, intent)
                    "queue" -> queue(intent)
                    "drive" -> drive(intent)
                    "drivestate" -> driveState()
                    "drivereset" -> driveReset(context)
                    "driveauth" -> driveAuth(intent)
                    "driveprobe" -> driveProbe(intent)
                    "driveretry" -> driveRetry(intent)
                    "posts" -> openPosts(intent)
                    "realbatch" -> realBatch(intent)
                    else -> single(intent)
                }
            } catch (error: Exception) {
                Log.w(TAG, "debug action failed", error)
            } finally {
                pending.finish()
            }
        }
    }

    private fun single(intent: Intent) {
        val url = intent.getStringExtra("url") ?: return
        val creator = intent.getStringExtra("creator") ?: "debugcreator"
        val post = intent.getStringExtra("post") ?: "1"
        val title = intent.getStringExtra("title") ?: "debug post"
        val name = intent.getStringExtra("name")
        val index = intent.getIntExtra("index", 1)
        val text = intent.getStringExtra("text").orEmpty()
        /** Nobody waits for it, like a download restarted from the progress list. */
        val noWait = intent.getBooleanExtra("nowait", false)
        /** Waits for the download, which can outlast a receiver: runs on its own. */
        scope.launch {
            val onDisk = downloadUtil.isAlreadyOnDisk(url, name, "fanbox", creator, post, title, null, null, index)
            val known = ledger.contains(url)
            Log.i(TAG, "start url=$url onDisk=$onDisk inLedger=$known")
            val id = downloadUtil.enqueueSystemDownload(url, name, "fanbox", creator, post, title, null, null, index)
            Log.i(TAG, "enqueued id=$id${if (noWait) " (nobody waits)" else ""}")
            if (noWait) return@launch
            val passwordNeeded = finisher.settle(listOf(id), mapOf(post to text))
            Log.i(TAG, "settled id=$id passwordNeeded=$passwordNeeded inLedger=${ledger.contains(url)}")
        }
    }

    /**
     * Queues files the way a post's "download all" does: they wait in the
     * list and reach the downloader as places free up.
     *
     *   ... --es action queue --es base http://127.0.0.1:8765 --ei count 8 --es seed q1 --es creator dbgqueue
     */
    private suspend fun queue(intent: Intent) {
        val base = intent.getStringExtra("base")?.trim()?.trimEnd('/') ?: return
        val count = intent.getIntExtra("count", 8).coerceIn(1, 100)
        val seed = intent.getStringExtra("seed") ?: "q1"
        val creator = intent.getStringExtra("creator") ?: "dbgqueue"
        repeat(count) { i ->
            val hash = sha256("$seed-q-$i")
            downloadUtil.enqueueWhenAllowed(
                url = "$base/data/${hash.take(2)}/${hash.substring(2, 4)}/$hash.png?f=q$i.png",
                fileName = "q$i.png",
                service = "fanbox",
                creatorName = creator,
                postId = "9900",
                postTitle = "queued batch",
                fileIndex = i + 1,
            )
        }
        Log.i(TAG, "queued $count files to wait for places")
    }

    /**
     * A queue with Google Drive links, through the real worker: made-up posts
     * whose text holds [links] (space separated), handed over as a selection,
     * so nothing is asked of the source. Use public test files only.
     *
     *   ... --es action drive --es links "https://drive.google.com/drive/folders/<id> https://drive.google.com/file/d/<id>/view"      *       [--es creator dbgdrive] [--es creatorId 9300] [--ei posts 1] [--es kinds DRIVE,IMAGE]
     */
    private suspend fun drive(intent: Intent) {
        val links = intent.getStringExtra("links")?.split(' ')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (links.isEmpty()) return
        val creator = intent.getStringExtra("creator") ?: "dbgdrive"
        val creatorId = intent.getStringExtra("creatorId") ?: "9300"
        val postCount = intent.getIntExtra("posts", 1).coerceIn(1, links.size)
        val kinds = intent.getStringExtra("kinds")?.split(',')
            ?.mapNotNull { runCatching { PawFileKind.valueOf(it.trim()) }.getOrNull() }?.toSet()
            ?.ifEmpty { null } ?: setOf(PawFileKind.DRIVE)
        val chunks = links.chunked((links.size + postCount - 1) / postCount)
        val list = chunks.mapIndexed { i, chunk ->
            PostDomain(
                id = "$creatorId${i + 1}",
                userId = creatorId,
                service = "fanbox",
                title = "drive test ${i + 1}",
                content = chunk.joinToString("") { "<p><a href=\"$it\">$it</a></p>" },
                substring = null,
                added = null,
                published = "2026-11-%02dT10:00:00".format(i + 1),
                edited = null,
                file = null,
                incompleteRewards = null,
                poll = null,
                attachments = emptyList(),
                tags = emptyList(),
                nextId = null,
                prevId = null,
                favedSeq = null,
                favCount = null,
            )
        }
        list.forEach { post -> comments.updateComments(post.service, post.userId, post.id, listOf(noComment)) }
        val path = handoff.saveMany(list)
        scheduler.enqueue(
            PawDownloadRequest(
                service = "fanbox",
                creatorId = creatorId,
                creatorName = creator,
                postId = null,
                kinds = kinds,
                batchPath = path,
            )
        )
        Log.i(TAG, "drive batch enqueued posts=${list.size} links=${links.size} kinds=$kinds")
    }

    private fun driveState() {
        val settings = driveAccounts.current()
        Log.i(TAG, "drive settings: mode=${settings.mode} accounts=${settings.accounts.size} default=${settings.defaultAccount != null} rules=${settings.rules.mapValues { it.value.account ?: "skip" }}")
        drivePending.all().forEach { link ->
            Log.i(TAG, "  pending ${link.creatorName}/${link.postId} ${link.ref.substringBefore(':')} reason=${link.reason} tried=${link.account != null}")
        }
        Log.i(TAG, "  pending total=${drivePending.all().size}")
    }

    /**
     * What Google answers for an account, without any screen: shows whether the
     * app is registered (NOT_REGISTERED) and whether the account has agreed.
     *
     *   ... --es action driveauth --es account someone@example.com
     */
    private suspend fun driveAuth(intent: Intent) {
        val account = intent.getStringExtra("account") ?: return
        val result = driveTokens.authorize(account)
        val text = when (result) {
            is su.afk.kemonos.browseextract.drive.DriveAuthorization.Granted -> "granted (token ${result.token.length} chars)"
            is su.afk.kemonos.browseextract.drive.DriveAuthorization.NeedsScreen -> "needs Google's screen"
            is su.afk.kemonos.browseextract.drive.DriveAuthorization.Failed -> "failed ${result.problem}: ${result.detail}"
        }
        Log.i(TAG, "driveauth: $text; registration=${driveTokens.registration()}")
    }

    /**
     * The real source, read only: which of a creator's posts mention google.com
     * (search), one post's text through the app's own client, the Drive links in
     * it and what the first one holds. Logs counts and kinds, downloads nothing.
     *
     *   ... --es action driveprobe --es service patreon --es creatorId 123 [--es postId 456]
     */
    private suspend fun driveProbe(intent: Intent) {
        val service = intent.getStringExtra("service") ?: return
        val creatorId = intent.getStringExtra("creatorId") ?: return
        val ids = pawPosts.postIdsContaining(service, creatorId, "google.com")
        Log.i(TAG, "driveprobe: search found ${ids?.size ?: "nothing (failed)"} posts")
        val postId = intent.getStringExtra("postId") ?: ids?.firstOrNull() ?: return
        su.afk.kemonos.utils.net.SourceRequestPacer.awaitTurn()
        val content = pawPosts.postContent(service, creatorId, postId)
        val refs = su.afk.kemonos.pawchive.drive.DriveLinks.find(content)
        Log.i(TAG, "driveprobe: post text ${content?.length ?: -1} chars, links ${refs.map { it.javaClass.simpleName }}")
        val first = refs.firstOrNull() ?: return
        val expander = su.afk.kemonos.pawchive.drive.DriveExpander(driveClients.web, driveClients.api, tokens = null)
        when (val result = expander.expand(first, account = null)) {
            is su.afk.kemonos.pawchive.drive.DriveExpansion.Files ->
                Log.i(TAG, "driveprobe: first link holds ${result.jobs.size} files in ${result.jobs.map { it.path.substringBeforeLast('/', "") }.distinct().size} folders")
            else -> Log.i(TAG, "driveprobe: first link: $result")
        }
    }

    /**
     * What the question's answer starts: a queue that retries the waiting links
     * of one creator with [account] (or as the settings decide, without it).
     *
     *   ... --es action driveretry [--es account someone@example.com] [--es creatorId 9300]
     */
    private fun driveRetry(intent: Intent) {
        val account = intent.getStringExtra("account")
        val creatorId = intent.getStringExtra("creatorId")
        val links = drivePending.all().filter { creatorId == null || it.creatorId == creatorId }
        val first = links.firstOrNull() ?: return Log.i(TAG, "driveretry: nothing waiting").let { }
        val mine = links.filter { it.creatorKey == first.creatorKey }
        val path = pawDrive.saveRetry(su.afk.kemonos.pawchive.drive.DriveRetry(account = account, links = mine))
        drivePending.remove(mine.map { it.key })
        scheduler.enqueue(
            PawDownloadRequest(
                service = first.service,
                creatorId = first.creatorId,
                creatorName = first.creatorName,
                postId = null,
                kinds = setOf(PawFileKind.DRIVE),
                drivePath = path,
            )
        )
        Log.i(TAG, "driveretry: ${mine.size} links of ${first.creatorName} with ${if (account == null) "the settings" else "an account"}")
    }

    private fun driveReset(context: Context) {
        drivePending.clear()
        driveAccounts.update { su.afk.kemonos.pawchive.drive.DriveAccountSettings(accounts = it.accounts, defaultAccount = it.defaultAccount) }
        su.afk.kemonos.pawchive.drive.DriveNotice.cancel(context)
        Log.i(TAG, "drive: pending cleared, mode and creator rules reset")
    }

    /**
     * Leaves the finisher's unpack record as a process killed in the middle of
     * unpacking [path] would: the next sweep should unpack it again.
     */
    private fun journal(context: Context, intent: Intent) {
        val path = intent.getStringExtra("path") ?: return
        val id = intent.getLongExtra("id", 999_999L)
        val file = File(context.filesDir, "paw-unpack-pending.txt")
        file.appendText("$id\t$path\n")
        Log.i(TAG, "journal now: ${file.readText().trim()}")
    }

    private suspend fun batch(context: Context, intent: Intent) {
        val base = intent.getStringExtra("base")?.trim()?.trimEnd('/') ?: return
        val posts = intent.getIntExtra("posts", 3).coerceIn(1, 50)
        val files = intent.getIntExtra("files", 4).coerceIn(1, 50)
        val creator = intent.getStringExtra("creator") ?: DEFAULT_CREATOR
        val creatorId = intent.getStringExtra("creatorId") ?: "9200"
        val seed = intent.getStringExtra("seed") ?: "s1"
        /** Adds one locked zip per post whose password is only written in the post. */
        val zipPassword = intent.getStringExtra("zippass")

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_HOST_BEFORE)) {
            prefs.edit().putString(KEY_HOST_BEFORE, urlPrefs.fileHostOverride(PawSite.SITE).value).commit()
        }
        urlPrefs.setFileHostOverride(PawSite.SITE, base)
        withTimeoutOrNull(5_000) { urlPrefs.fileHostOverride(PawSite.SITE).first { it == base } }

        val list = (1..posts).map { p ->
            PostDomain(
                id = "$creatorId$p",
                userId = creatorId,
                service = "fanbox",
                title = "update test $p",
                content = zipPassword?.let { "<p>テスト用の投稿です。</p><p>解凍パスワード：$it</p>" } ?: "",
                substring = null,
                added = null,
                published = "2026-11-%02dT10:00:00".format(p.coerceAtMost(28)),
                edited = null,
                file = null,
                incompleteRewards = null,
                poll = null,
                attachments = (1..files).map { f ->
                    val hash = sha256("$seed-$creatorId-$p-$f")
                    AttachmentDomain(server = null, path = "/${hash.take(2)}/${hash.substring(2, 4)}/$hash.png", name = "pic$f.png")
                } + listOfNotNull(zipPassword?.let {
                    val hash = sha256("$seed-$creatorId-$p-zip")
                    AttachmentDomain(server = null, path = "/${hash.take(2)}/${hash.substring(2, 4)}/$hash.zip", name = "archive.zip")
                }),
                tags = emptyList(),
                nextId = null,
                prevId = null,
                favedSeq = null,
                favCount = null,
            )
        }
        /** A cached (empty) comment list: the worker would otherwise ask the real site for these made-up posts. */
        list.forEach { post -> comments.updateComments(post.service, post.userId, post.id, listOf(noComment)) }
        val path = handoff.saveMany(list)
        scheduler.enqueue(
            PawDownloadRequest(
                service = "fanbox",
                creatorId = creatorId,
                creatorName = creator,
                postId = null,
                kinds = if (zipPassword != null) setOf(PawFileKind.IMAGE, PawFileKind.ZIP) else setOf(PawFileKind.IMAGE),
                batchPath = path,
            )
        )
        Log.i(TAG, "batch enqueued posts=$posts files=$files seed=$seed host=${urlPrefs.fileHostOverride(PawSite.SITE).value}")
    }

    /**
     * Rows of both downloaders, asked in chunks: thousands of ids in one query
     * break DownloadManager ("Expression tree is too large"). With more than
     * [STATUS_ROWS] rows only the newest are listed, after the counts.
     */
    private suspend fun status(context: Context) {
        val items = tracked.observeAll().first()
        val rows = HashMap<Long, String>()
        val counts = HashMap<String, Int>()
        items.map { it.downloadId }.filter { it >= 0 }.chunked(400).forEach { chunk ->
            rowsOf.rows(chunk).values.forEach { row ->
                val kind = if (row.id >= 1_000_000_000_000L) "app" else "system"
                counts.merge("$kind:${statusName(row.status)}", 1, Int::plus)
                rows[row.id] = "$kind status=${statusName(row.status)} reason=${row.reason} bytes=${row.bytesSoFar}/${row.totalBytes} local=${row.localUri?.substringAfterLast("/files/")}"
            }
        }
        Log.i(TAG, "status: ${items.size} tracked, ledger=${ledger.size()}, rows ${counts.toSortedMap()}")
        items.sortedBy { it.downloadId }.takeLast(STATUS_ROWS).forEach { item ->
            Log.i(TAG, "  #${item.downloadId} ${item.creatorName}/${item.postId}/${item.fileName} ${rows[item.downloadId] ?: "status=gone"} label=${item.lastErrorLabel}")
        }
        val works = WorkManager.getInstance(context).getWorkInfosByTag(PawDownloadScheduler.WORK_TAG).get()
        works.forEach { Log.i(TAG, "  work ${it.id} state=${it.state} attempts=${it.runAttemptCount} stopReason=${it.stopReason}") }
        val sweeps = WorkManager.getInstance(context).getWorkInfosByTag(PawSweeper.WORK_TAG).get()
        sweeps.forEach { Log.i(TAG, "  sweep ${it.id} state=${it.state} attempts=${it.runAttemptCount}") }
        val journal = File(context.filesDir, "paw-unpack-pending.txt")
        Log.i(TAG, "  unpack journal: ${if (journal.isFile) journal.readText().trim().ifEmpty { "(empty)" } else "(none)"}")
    }

    /**
     * Opens a creator's posts in the Download menu's creators tab without a
     * Pawchive login (the list comes from the public API), for trying the
     * real post and download screens on a test phone:
     *
     *   ... --es action posts --es service fanbox --es creatorId <id> --es creatorName <name>
     */
    /**
     * Real posts by id, as a selection from the posts list would hand them over
     * (the real source, the real worker):
     *   ... --es action realbatch --es service fanbox --es creatorId 1000 --es creatorName name
     *       --es ids "2000,2001" [--es kinds IMAGE,GIF]
     */
    private suspend fun realBatch(intent: Intent) {
        val service = intent.getStringExtra("service") ?: return
        val creatorId = intent.getStringExtra("creatorId") ?: return
        val name = intent.getStringExtra("creatorName") ?: creatorId
        val ids = intent.getStringExtra("ids")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val kinds = intent.getStringExtra("kinds")?.split(',')?.mapNotNull { k -> PawFileKind.entries.firstOrNull { it.name == k.trim() } }?.toSet()
            ?: setOf(PawFileKind.IMAGE)
        val found = ids.mapNotNull { id -> pawPosts.findPost(service, creatorId, id).also { if (it == null) Log.w(TAG, "realbatch: no post $id") } }
        if (found.isEmpty()) return
        val path = handoff.saveMany(found)
        scheduler.enqueue(
            PawDownloadRequest(
                service = service,
                creatorId = creatorId,
                creatorName = name,
                postId = null,
                kinds = kinds,
                batchPath = path,
            )
        )
        Log.i(TAG, "realbatch enqueued ${found.size} posts kinds=$kinds")
    }

    private fun openPosts(intent: Intent) {
        val service = intent.getStringExtra("service") ?: return
        val creatorId = intent.getStringExtra("creatorId") ?: return
        val name = intent.getStringExtra("creatorName") ?: creatorId
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            navigationManager.switchTab(su.afk.kemonos.navigation.tab.BottomTab.FAVORITES)
            navigationManager.navigate(su.afk.kemonos.pawchive.PawDestination.Posts(service = service, creatorId = creatorId, creatorName = name))
            Log.i(TAG, "opened posts of $service/$creatorId")
        }
    }

    private suspend fun forget(context: Context, creator: String) {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val mine = tracked.observeAll().first().filter { it.creatorName == creator }
        mine.forEach { item ->
            runCatching { manager.remove(item.downloadId) }
            tracked.delete(item.downloadId)
        }
        Log.i(TAG, "forgot ${mine.size} rows of $creator")
    }

    private suspend fun restore(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_HOST_BEFORE)) {
            Log.i(TAG, "restore: nothing to restore, host=${urlPrefs.fileHostOverride(PawSite.SITE).value}")
            return
        }
        val before = prefs.getString(KEY_HOST_BEFORE, "").orEmpty()
        urlPrefs.setFileHostOverride(PawSite.SITE, before)
        prefs.edit().remove(KEY_HOST_BEFORE).commit()
        Log.i(TAG, "restore: file host back to '$before'")
    }

    private fun statusName(status: Int): String = when (status) {
        DownloadManager.STATUS_PENDING -> "PENDING"
        DownloadManager.STATUS_RUNNING -> "RUNNING"
        DownloadManager.STATUS_PAUSED -> "PAUSED"
        DownloadManager.STATUS_SUCCESSFUL -> "OK"
        DownloadManager.STATUS_FAILED -> "FAILED"
        else -> status.toString()
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "DebugDownload"
        const val STATUS_ROWS = 60
        const val PREFS = "debug_download"
        const val KEY_HOST_BEFORE = "file_host_before"
        const val DEFAULT_CREATOR = "dbgupdate"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
