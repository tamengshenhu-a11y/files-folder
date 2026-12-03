package su.afk.kemonos.vault

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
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
import su.afk.kemonos.vault.store.KickGate
import su.afk.kemonos.vault.store.SendTiming
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The sending goes on by itself after whatever stopped it (0.1.8): a request
 * Android never started is asked for again, a cut-off pass waits minutes and
 * not hours, and a token that cannot be had for a moment is tried again like
 * a lost connection instead of stopping the sending.
 */
class SendResumeTest {

    private val minute = 60_000L

    @Test
    fun `a worker Android never starts is asked for again`() {
        val gate = KickGate(staleMs = minute)
        /** The first kick asks; Android takes it and never starts it (stopped, held back by a quota). */
        assertEquals(KickGate.Ask.REPLACE, gate.ask(now = 0, force = false, workers = 0))
        /** Kicks right after wait for it: it may start any moment and will see the files. */
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 10_000, force = false, workers = 0))
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 59_000, force = false, workers = 0))
        /** A minute on it has not started: asked for anew, replacing the one held back, so it runs now. Before 0.1.8 this kick (and every later one) was lost. */
        assertEquals(KickGate.Ask.REPLACE, gate.ask(now = 61_000, force = false, workers = 0))
        assertEquals(KickGate.Ask.NONE, gate.ask(now = 62_000, force = false, workers = 0))
        assertEquals(KickGate.Ask.REPLACE, gate.ask(now = 125_000, force = false, workers = 0))
    }

    @Test
    fun `while a worker runs one more follows it, not one per file`() {
        val gate = KickGate(staleMs = minute)
        gate.started()
        /** Files arrive while a worker sends: one request follows it ... */
        assertEquals(KickGate.Ask.APPEND, gate.ask(now = 0, force = false, workers = 1))
        /** ... and the hundreds of files after it do not each add one. */
        for (t in 1L..100L) assertEquals(KickGate.Ask.NONE, gate.ask(now = t * 100, force = false, workers = 1))
        /** The next worker started: the next kick asks again. */
        gate.started()
        assertEquals(KickGate.Ask.APPEND, gate.ask(now = 20_000, force = false, workers = 1))
    }

    @Test
    fun `the person asking always asks Android`() {
        val gate = KickGate(staleMs = minute)
        assertEquals(KickGate.Ask.REPLACE, gate.ask(now = 0, force = false, workers = 0))
        assertEquals(KickGate.Ask.REPLACE, gate.ask(now = 1_000, force = true, workers = 0))
        assertEquals(KickGate.Ask.APPEND, gate.ask(now = 2_000, force = true, workers = 1))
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
