package su.afk.kemonos.vault

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.drive.DriveAuth
import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.TransferMemory
import su.afk.kemonos.vault.drive.VaultDriveApi
import su.afk.kemonos.vault.drive.VaultTransfer
import su.afk.kemonos.vault.store.ForegroundRule
import su.afk.kemonos.vault.store.KickGate
import su.afk.kemonos.vault.store.SendTiming
import su.afk.kemonos.vault.store.lockWhile
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The sending goes on by itself after whatever stopped it (0.1.8): a request
 * Android never started is asked for again, a cut-off pass waits minutes and
 * not hours, and a token that cannot be had for a moment is tried again like
 * a lost connection instead of stopping the sending.
 *
 * 0.1.9: no request piles up behind a running worker, a locked vault does not
 * start pass after pass, a stopped transfer job leaves no handover behind, and
 * a worker asks for a foreground service only where Android allows one.
 */
class SendResumeTest {

    private val minute = 60_000L

    private val hour = 60 * minute

    @Test
    fun `a worker Android never starts is asked for again`() {
        val gate = KickGate(staleMs = minute)
        /** The first kick asks; Android takes it and never starts it (stopped, held back by a quota). */
        assertEquals(KickGate.Ask.NEW, gate.ask(now = 0, force = false, workers = 0))
        /** Kicks right after wait for it: it may start any moment and will see the files. */
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 10_000, force = false, workers = 0))
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 59_000, force = false, workers = 0))
        /** A minute on it has not started: asked for anew, replacing the one held back, so it runs now. Before 0.1.8 this kick (and every later one) was lost. */
        assertEquals(KickGate.Ask.NEW, gate.ask(now = 61_000, force = false, workers = 0))
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 62_000, force = false, workers = 0))
        assertEquals(KickGate.Ask.NEW, gate.ask(now = 125_000, force = false, workers = 0))
    }

    @Test
    fun `while a worker runs, kicks pile up nothing behind it`() {
        val gate = KickGate(staleMs = minute)
        gate.started()
        /**
         * Six hours of sending while an import adds files (a kick each, many
         * a minute): the running pass takes them, nothing is queued. 0.1.8
         * queued one more worker behind it every minute: 360 by then, which
         * ran one after another afterwards.
         */
        var asked = 0
        for (t in 0L until 6 * 60 * 10) if (gate.ask(now = t * 6_000, force = false, workers = 1) != KickGate.Ask.NONE) asked++
        assertEquals(0, asked)
        /** The person asking nudges the running pass; no second worker either. */
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 6 * hour, force = true, workers = 1))
        /** It ended: the next kick (its own, for files that came at its very end) asks for one. */
        assertEquals(KickGate.Ask.NEW, gate.ask(now = 6 * hour + 1, force = false, workers = 0))
    }

    @Test
    fun `the person asking always asks Android when nothing runs`() {
        val gate = KickGate(staleMs = minute)
        assertEquals(KickGate.Ask.NEW, gate.ask(now = 0, force = false, workers = 0))
        assertEquals(KickGate.Ask.NEW, gate.ask(now = 1_000, force = true, workers = 0))
    }

    @Test
    fun `a pass that finds the vault locked does not start again at once`() {
        /** The worker's loop: another pass while files came at the end of the last one. */
        fun passes(needsPerson: Boolean, again: (Boolean, Boolean) -> Boolean): Int {
            var count = 0
            /** A download finished while the vault was locked: the request stays standing (the pass sends nothing). */
            val pending = true
            do count++ while (again(needsPerson, pending) && count < 1_000)
            return count
        }
        assertEquals(1, passes(needsPerson = true) { person, pending -> SendTiming.passAgain(done = true, needsPerson = person, handedOver = false, pending = pending) })
        /** 0.1.8's test (done, not handed over, a request standing) started pass after pass, without end. */
        assertEquals(1_000, passes(needsPerson = true) { _, pending -> pending })
        /** Files that came while a pass ended still get one more pass at once. */
        assertTrue(SendTiming.passAgain(done = true, needsPerson = false, handedOver = false, pending = true))
        assertFalse(SendTiming.passAgain(done = true, needsPerson = false, handedOver = true, pending = true))
        assertFalse(SendTiming.passAgain(done = false, needsPerson = false, handedOver = false, pending = true))
        assertFalse(SendTiming.passAgain(done = true, needsPerson = false, handedOver = false, pending = false))
    }

    @Test
    fun `a transfer job stopped while it waits for a worker's pass leaves no handover behind`() = runBlocking {
        val pass = Mutex()
        var handover = false
        /** A worker's pass holds the sending. */
        pass.lock()
        val job = launch { pass.lockWhile { handover = it } }
        withTimeout(5_000) { while (!handover) yield() }
        /** Android stops the job while it waits (no network, the person). */
        job.cancelAndJoin()
        /** In 0.1.8 the flag stayed on: every worker after that stopped at once for a job that was gone. */
        assertFalse(handover)

        /** A job that gets the sending: off as well, the worker's pass done. */
        val next = launch {
            pass.lockWhile { handover = it }
            pass.unlock()
        }
        withTimeout(5_000) { while (!handover) yield() }
        pass.unlock()
        next.join()
        assertFalse(handover)
        assertFalse(pass.isLocked)
    }

    @Test
    fun `a worker asks for a foreground service only where Android allows one`() {
        val now = 30 * 24 * hour
        /** Before Android 12 a worker in the background may start one. */
        assertTrue(ForegroundRule.mayStart(sdk = 30, visible = false, unrestricted = false, refusedAt = 0, now = now))
        /** From Android 12, the app closed and its battery use optimised: refused, so the worker runs plain. */
        assertFalse(ForegroundRule.mayStart(sdk = 31, visible = false, unrestricted = false, refusedAt = 0, now = now))
        assertFalse(ForegroundRule.mayStart(sdk = 35, visible = false, unrestricted = false, refusedAt = 0, now = now))
        /** On the screen, or with battery use unrestricted: allowed. */
        assertTrue(ForegroundRule.mayStart(sdk = 35, visible = true, unrestricted = false, refusedAt = 0, now = now))
        assertTrue(ForegroundRule.mayStart(sdk = 35, visible = false, unrestricted = true, refusedAt = 0, now = now))
        /** Android refused one, or stopped one at its 6 hours (Android 15): plain until the app is opened ... */
        assertFalse(ForegroundRule.mayStart(sdk = 35, visible = false, unrestricted = true, refusedAt = now - hour, now = now))
        assertFalse(ForegroundRule.mayStart(sdk = 30, visible = false, unrestricted = false, refusedAt = now - hour, now = now))
        /** ... which gives the hours back, ... */
        assertTrue(ForegroundRule.mayStart(sdk = 35, visible = true, unrestricted = true, refusedAt = now - hour, now = now))
        /** (refused a moment ago, even on the screen: not asked again at once, so no worker follows worker) ... */
        assertFalse(ForegroundRule.mayStart(sdk = 35, visible = true, unrestricted = true, refusedAt = now - 10_000, now = now))
        /** ... or for a day at most. */
        assertTrue(ForegroundRule.mayStart(sdk = 35, visible = false, unrestricted = true, refusedAt = now - 25 * hour, now = now))
    }

    @Test
    fun `a cut-off pass waits minutes, never hours`() {
        val waits = (0 until 12).map { SendTiming.soon(it) }
        assertEquals(listOf(1, 2, 4, 8, 10, 10, 10, 10, 10, 10, 10, 10).map { it * minute }, waits)
        /**
         * WorkManager's Result.retry() (used before) waits 30 s and doubles
         * each time up to 5 hours: after 10 cuts in a row the next try came
         * more than 4 hours later, which looked like a sending that stopped.
         */
        val workManager = (0 until 12).map { (30_000L shl it).coerceAtMost(5 * 60 * minute) }
        assertTrue(workManager[9] > 4 * 60 * minute)
        assertTrue(waits.all { it <= 10 * minute })
    }

    private val master = MasterKey.generate()

    private class Memory : TransferMemory {
        override fun session(tag: String): String? = null
        override fun setSession(tag: String, url: String) {}
        override fun dropSession(tag: String) {}
        override fun id(tag: String): String? = null
        override fun setId(tag: String, id: String) {}
        override fun head(tag: String): ByteArray? = null
        override fun setHead(tag: String, head: ByteArray) {}
        override fun forget(tag: String) {}
    }

    private fun smallFile(): Pair<File, SealedPlan> {
        val bytes = Random(7).nextBytes(50_000)
        val file = File.createTempFile("plain", ".bin").apply { deleteOnExit() }
        file.writeBytes(bytes)
        return file to SealedPlan.create(master, VaultMeta("a.jpg", bytes.size.toLong(), 1_000L, null), null, bytes.size.toLong())
    }

    @Test
    fun `a token that cannot be had for a moment is tried again`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val asked = AtomicInteger()
            /** Play services did not answer twice (the hourly token renewal), then did. */
            val auth = object : DriveAuth {
                override suspend fun token(): String {
                    if (asked.incrementAndGet() <= 2) throw IOException("Google の認証が一時的に使えません: did not answer")
                    return "token"
                }
                override suspend fun invalidate(token: String) {}
            }
            val api = VaultDriveApi(OkHttpClient(), auth, base = drive.base, pause = {})
            val (file, plan) = smallFile()
            val entry = VaultTransfer(api, Memory(), useIds = false).send("t", plan, file, "enc", "parent", emptyMap(), 1_000L)
            assertEquals(plan.cipherSize, drive.files.getValue(entry.id).content.size.toLong())
            assertEquals(3, asked.get())
        }
    }

    @Test
    fun `a token that stays away ends the pass as a cut, not as a sign-in`() = runBlocking {
        FakeDrive(latencyMs = 0).use { drive ->
            val auth = object : DriveAuth {
                override suspend fun token(): String = throw IOException("Google の認証が一時的に使えません: did not answer")
                override suspend fun invalidate(token: String) {}
            }
            val api = VaultDriveApi(OkHttpClient(), auth, base = drive.base, pause = {})
            val (file, plan) = smallFile()
            try {
                VaultTransfer(api, Memory(), useIds = false).send("t", plan, file, "enc", "parent", emptyMap(), 1_000L)
                fail("sent without a token")
            } catch (signIn: DriveAuthException) {
                fail("a passing failure must not ask the person to sign in (the sending stopped for good before): $signIn")
            } catch (cut: DriveHttpException) {
                /** A cut: the pass ends "Soon" and goes on by itself a minute later. */
                assertTrue(cut.retryable)
            }
        }
    }
}
