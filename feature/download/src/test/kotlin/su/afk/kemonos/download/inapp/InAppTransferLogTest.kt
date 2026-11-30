package su.afk.kemonos.download.inapp

import android.app.DownloadManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class InAppTransferLogTest {

    private lateinit var dir: File
    private lateinit var file: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("inapplog").toFile()
        file = File(dir, "log.txt")
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun row(id: Long, title: String = "0001_20260101_t_01.png") = InAppRow(
        id = id,
        url = "https://example.test/data/ab/cd/$id.png?f=x",
        destination = File(dir, "staging/Pawchiv/c/$id/$title").path,
        title = title,
        createdAtMs = 1_000L + id,
        wifiOnly = id % 2 == 0L,
    )

    @Test
    fun `finished rows come back as they were`() {
        val log = InAppTransferLog(file)
        val a = row(1)
        log.added(a)
        log.changed(a.copy(status = DownloadManager.STATUS_SUCCESSFUL, totalBytes = 10, localPath = a.destination, modifiedAtMs = 5_000))
        val b = row(2)
        log.added(b)
        log.changed(b.copy(status = DownloadManager.STATUS_FAILED, reason = 404, modifiedAtMs = 6_000))

        val rows = InAppTransferLog(file).load()
        assertEquals(DownloadManager.STATUS_SUCCESSFUL, rows[1]!!.status)
        assertEquals(10L, rows[1]!!.totalBytes)
        assertEquals(a.destination, rows[1]!!.localPath)
        assertEquals(5_000L, rows[1]!!.modifiedAtMs)
        assertEquals(DownloadManager.STATUS_FAILED, rows[2]!!.status)
        assertEquals(404, rows[2]!!.reason)
        assertEquals(true, rows[2]!!.wifiOnly)
        assertEquals(a.url, rows[1]!!.url)
    }

    @Test
    fun `a download cut off by process death comes back paused, with what it got`() {
        val log = InAppTransferLog(file)
        val a = row(3)
        log.added(a)
        log.changed(a.copy(status = DownloadManager.STATUS_RUNNING, modifiedAtMs = 7_000))
        a.partFile.parentFile!!.mkdirs()
        a.partFile.writeBytes(ByteArray(1234))

        val back = InAppTransferLog(file).load()[3]!!
        assertEquals(DownloadManager.STATUS_PAUSED, back.status)
        assertEquals(DownloadManager.PAUSED_UNKNOWN, back.reason)
        assertEquals(1234L, back.doneBytes)
        /** Когда в последний раз менялось — от этого зависит, держит ли она место. */
        assertEquals(7_000L, back.modifiedAtMs)
    }

    @Test
    fun `removed rows are gone`() {
        val log = InAppTransferLog(file)
        log.added(row(4))
        log.added(row(5))
        log.removed(4)
        val rows = InAppTransferLog(file).load()
        assertNull(rows[4])
        assertEquals(setOf(5L), rows.keys)
    }

    @Test
    fun `tabs, line breaks and backslashes in names survive`() {
        val log = InAppTransferLog(file)
        val odd = row(6, title = "a\tb\nc\\d_日本語.png")
        log.added(odd)
        val back = InAppTransferLog(file).load()[6]!!
        assertEquals("a\tb\nc\\d_日本語.png", back.title)
        assertEquals(odd.destination, back.destination)
    }

    @Test
    fun `a long log is compacted without losing state`() {
        val log = InAppTransferLog(file)
        val rows = (1L..10L).map(::row)
        rows.forEach(log::added)
        repeat(400) { n ->
            rows.forEach { log.changed(it.copy(status = DownloadManager.STATUS_RUNNING, modifiedAtMs = n.toLong())) }
        }
        rows.forEach { log.changed(it.copy(status = DownloadManager.STATUS_SUCCESSFUL, totalBytes = it.id, localPath = it.destination, modifiedAtMs = 9_999)) }
        val before = file.readLines().size
        val loaded = InAppTransferLog(file).load()
        val after = file.readLines().size
        assertTrue("$before → $after", after < before && after == 20)
        assertEquals(10, loaded.size)
        assertTrue(loaded.values.all { it.status == DownloadManager.STATUS_SUCCESSFUL && it.modifiedAtMs == 9_999L })
        assertEquals(10, InAppTransferLog(file).load().size)
    }
}
