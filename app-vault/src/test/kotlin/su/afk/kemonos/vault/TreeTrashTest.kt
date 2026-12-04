package su.afk.kemonos.vault

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.browse.TrashNotice
import su.afk.kemonos.vault.crypto.VaultPack
import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.DriveLimitReached
import su.afk.kemonos.vault.drive.LimitKind
import su.afk.kemonos.vault.store.TrashResult
import su.afk.kemonos.vault.store.TreeTrash
import su.afk.kemonos.vault.store.VNode
import su.afk.kemonos.vault.store.VaultTree

class TreeTrashTest {

    private fun folder(id: String, parent: String, name: String = id) = VNode(id, parent, name, folder = true)
    private fun file(id: String, parent: String, name: String = id) = VNode(id, parent, name, folder = false, size = 1)

    /**
     * root
     *  └ creator
     *     ├ postA: a1, a2
     *     ├ postB: b1, pack#0, pack#1
     *     └ loose
     */
    private val pack0 = VaultPack.memberId("pack", 0)
    private val pack1 = VaultPack.memberId("pack", 1)
    private val tree = VaultTree.of(
        "root",
        listOf(
            folder("creator", "root"),
            folder("postA", "creator"), file("a1", "postA"), file("a2", "postA"),
            folder("postB", "creator"), file("b1", "postB"), file(pack0, "postB"), file(pack1, "postB"),
            file("loose", "creator"),
        ),
    )

    private fun refused(reason: String, code: Int = 403) = DriveHttpException(code, reason, "Drive $code $reason")

    /** A Drive that refuses the ids in [refuse] (a folder: while anything is left in it, when [whileFull]). */
    private inner class Drive(
        val refuse: Map<String, () -> Exception> = emptyMap(),
        val whileFull: Map<String, () -> Exception> = emptyMap(),
    ) {
        val asked = ArrayList<String>()
        val gone = LinkedHashSet<String>()
        val members = ArrayList<Pair<String, Set<Int>>>()
        var now = tree

        fun trash(at: VaultTree = tree, folder: VNode = tree.node("creator")!!): TrashResult = runBlocking {
            TreeTrash(
                tree = at,
                trashItem = { id ->
                    asked += id
                    refuse[id]?.let { throw it() }
                    if (now.childrenOf(id).isNotEmpty()) whileFull[id]?.let { throw it() }
                },
                trashMembers = { packId, indices -> members += packId to indices },
                forget = { id ->
                    gone += id
                    now = now.minus(id)
                },
            ).run(folder)
        }
    }

    @Test
    fun aFolderDriveTakesGoesInOneRequest() {
        val drive = Drive()
        val result = drive.trash()
        assertTrue(result.complete)
        assertEquals(listOf("creator"), drive.asked)
        assertEquals(setOf("creator"), drive.gone)
    }

    @Test
    fun aFolderDriveNoLongerHasCountsAsGone() {
        val drive = Drive(refuse = mapOf("creator" to { refused("notFound", 404) }))
        assertTrue(drive.trash().complete)
        assertEquals(setOf("creator"), drive.gone)
    }

    @Test
    fun aFolderRefusedWholeGoesInPiecesThenItself() {
        /** Drive gives up on the whole folder, takes its pieces, then the empty folder. */
        val drive = Drive(whileFull = mapOf("creator" to { refused("backendError", 500) }))
        val result = drive.trash()
        assertTrue(result.complete)
        assertEquals(listOf("creator", "postA", "postB", "loose", "creator"), drive.asked)
        assertTrue("creator" in drive.gone)
    }

    @Test
    fun somethingThisAppMayNotTouchKeepsOnlyItsFolders() {
        /** postB holds a file of another app (not visible here): Drive refuses postB and so the creator. */
        val notOurs = { refused("appNotAuthorizedToChild") }
        val drive = Drive(refuse = mapOf("creator" to notOurs, "postB" to notOurs))
        val result = drive.trash()
        assertFalse(result.complete)
        assertEquals(listOf("postB", "creator"), result.left.map { it.id })
        assertEquals("appNotAuthorizedToChild", result.refusal?.reason)
        /** postA went whole; postB's own files went one by one, the pack's members together. */
        assertTrue("postA" in drive.gone)
        assertTrue("b1" in drive.gone)
        assertTrue("loose" in drive.gone)
        assertEquals(listOf("pack" to setOf(0, 1)), drive.members)
        assertEquals(2 + 1 + 2 + 1, result.moved)
        /** The creator is not asked for again while postB stays in it. */
        assertEquals(1, drive.asked.count { it == "creator" })
    }

    @Test
    fun aFileDriveRefusesStaysAndTheOthersGo() {
        val drive = Drive(
            refuse = mapOf("creator" to { refused("appNotAuthorizedToChild") }, "postA" to { refused("appNotAuthorizedToChild") }, "a2" to { refused("insufficientFilePermissions") }),
        )
        val result = drive.trash()
        assertEquals(listOf("postA", "creator"), result.left.map { it.id })
        assertTrue("a1" in drive.gone)
        assertFalse("a2" in drive.gone)
        assertTrue("postB" in drive.gone)
    }

    @Test
    fun noNetworkStopsEverything() {
        /** The folder was not answered in time; then a file gets no answer either: the network is down. */
        val drive = Drive(refuse = mapOf("creator" to { refused("", 0) }, "postA" to { refused("", 0) }, "a1" to { refused("", 0) }))
        try {
            drive.trash()
            fail("expected the network failure")
        } catch (e: DriveHttpException) {
            assertEquals(0, e.code)
        }
        assertFalse("postB" in drive.asked)
    }

    @Test
    fun failuresNotAboutTheItemAreNotSplit() {
        for (error in listOf<() -> Exception>(
            { refused("userRateLimitExceeded") },
            { refused("dailyLimitExceeded") },
            { DriveAuthException("sign in") },
            { DriveLimitReached(LimitKind.API_DAILY, 0) },
        )) {
            val drive = Drive(refuse = mapOf("creator" to error))
            try {
                drive.trash()
                fail("expected a failure")
            } catch (_: Exception) {
            }
            assertEquals(listOf("creator"), drive.asked)
            assertTrue(drive.gone.isEmpty())
        }
    }

    @Test
    fun theFirstRealRefusalIsTheOneShown() {
        val drive = Drive(
            refuse = mapOf("creator" to { refused("", 0) }, "postA" to { refused("appNotAuthorizedToChild") }, "a1" to { refused("appNotAuthorizedToChild") }),
        )
        assertEquals("appNotAuthorizedToChild", drive.trash().refusal?.reason)
    }

    // ---- through Drive's own answers ----------------------------------------------------------

    private val auth = object : su.afk.kemonos.vault.drive.DriveAuth {
        override suspend fun token() = "token"
        override suspend fun invalidate(token: String) {}
    }

    @Test
    fun drivesRefusalsAndMissingItemsOverHttp() = FakeDrive(latencyMs = 0).use { drive ->
        val api = su.afk.kemonos.vault.drive.VaultDriveApi(okhttp3.OkHttpClient(), auth, base = drive.base, pause = {})
        /** All of the tree is on Drive but a2 (gone meanwhile) and the pack (members go through trashMembers). */
        listOf("creator", "postA", "postB").forEach { drive.seed(it, folder = true) }
        listOf("a1", "b1", "loose").forEach { drive.seed(it) }
        drive.refuseTrash["creator"] = "appNotAuthorizedToChild"
        drive.refuseTrash["postB"] = "appNotAuthorizedToChild"
        val forgotten = ArrayList<String>()
        val result = runBlocking {
            TreeTrash(tree, trashItem = { api.trash(it) }, trashMembers = { _, _ -> }, forget = { forgotten += it }).run(tree.node("creator")!!)
        }
        assertEquals(listOf("postB", "creator"), result.left.map { it.id })
        assertEquals(403, result.refusal?.code)
        assertEquals("appNotAuthorizedToChild", result.refusal?.reason)
        assertEquals(setOf("postA", "b1", "loose"), drive.trashed.keys)
        assertEquals(setOf("postA", "b1", "loose"), forgotten.toSet())
        /** Refusals are not retried as if Drive were busy: creator once, postB before and after its files. */
        assertEquals(1 + 1 + 2 + 1 + 1, drive.count("patch"))
    }

    // ---- what the screen says -----------------------------------------------------------------

    @Test
    fun noticesSayWhatWentAndWhy() {
        assertEquals("「k」を Google ドライブのゴミ箱へ移しました（30 日以内ならドライブから戻せます）。", TrashNotice.of("k", false, TrashResult()))
        val creator = tree.node("creator")!!
        val postB = tree.node("postB")!!
        val partial = TrashNotice.of("creator", false, TrashResult(listOf(postB, creator), refused("appNotAuthorizedToChild"), moved = 6))
        assertTrue(partial, partial.startsWith("中のファイル 6 件はゴミ箱へ移しましたが、「creator」と中のフォルダ 1 個は Google ドライブに断られて残りました。"))
        assertTrue(partial, "このアプリが作っていないもの" in partial && "（403 appNotAuthorizedToChild）" in partial)
        val alone = TrashNotice.of("creator", false, TrashResult(listOf(creator), refused("backendError", 500)))
        assertTrue(alone, alone.startsWith("「creator」は Google ドライブに断られて残りました。Google ドライブ側の一時的な不調"))
        assertTrue(alone, alone.endsWith("（500 backendError）「ドライブで開く」で残ったフォルダを確かめられます。"))
    }

    @Test
    fun whatTheScreenSaysWhenSomethingOfAnotherAppStaysInTheCreator() {
        val creator = tree.node("creator")!!
        assertEquals(
            "中のファイル 4969 件はゴミ箱へ移しましたが、「kurokawabind」は Google ドライブに断られて残りました。" +
                "このアプリが作っていないもの（ドライブのサイトや別のアプリで入れたファイルなど）が中にあり、このアプリからは見えず、動かせません。" +
                "「ドライブで開く」でフォルダを開いてそれを削除し、もう一度ここでゴミ箱へ移してください。（403 appNotAuthorizedToChild）",
            TrashNotice.of("kurokawabind", false, TrashResult(listOf(creator), refused("appNotAuthorizedToChild"), moved = 4969)),
        )
        assertEquals("https://drive.google.com/drive/folders/1AbC-x_9", TrashNotice.driveUrl("1AbC-x_9"))
    }

    @Test
    fun failureNoticesNameTheCause() {
        assertTrue(TrashNotice.failed("k", refused("", 0)).endsWith("通信できませんでした。ネットワークを確かめてください。"))
        assertTrue(TrashNotice.failed("k", DriveAuthException("x")).contains("Google アカウントの確認"))
        assertTrue(TrashNotice.failed("k", DriveLimitReached(LimitKind.API_DAILY, 0)).contains("依頼の上限"))
        assertTrue(TrashNotice.failed("k", refused("userRateLimitExceeded")).contains("混み合っています"))
        val forbidden = TrashNotice.failed("kurokawabind", refused("forbidden"))
        assertEquals("「kurokawabind」を削除できませんでした。Google ドライブが受け付けませんでした。（403 forbidden）", forbidden)
        assertTrue(TrashNotice.failed("k", IllegalStateException("vault not open")).contains("IllegalStateException: vault not open"))
    }
}
