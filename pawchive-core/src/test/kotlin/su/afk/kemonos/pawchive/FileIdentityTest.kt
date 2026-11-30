package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.FileDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.pawchive.download.FileIdentity
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.download.fileKeys

class FileIdentityTest {

    private val hash = "3f1a9c0e8b7d6a5f4e3d2c1b0a9f8e7d6c5b4a3f2e1d0c9b8a7f6e5d4c3b2a1f"

    @Test
    fun `the same file is the same key on any host, with any query, from a post path`() {
        val a = FileIdentity.keyOf("https://n1.pawchive.pw/data/3f/1a/$hash.png?f=0001_20260301_title_01.png")
        val b = FileIdentity.keyOf("https://n3.pawchive.pw/data/3f/1a/$hash.png")
        val c = FileIdentity.keyOf("/3f/1a/$hash.png")
        val upper = FileIdentity.keyOf("/3f/1a/${hash.uppercase()}.png")
        assertEquals("h:$hash", a)
        assertEquals(a, b)
        assertEquals(a, c)
        assertEquals(a, upper)
    }

    @Test
    fun `different files differ, and names without a hash fall back to the path`() {
        val other = "0".repeat(64)
        assertNotEquals(FileIdentity.keyOf("/3f/1a/$hash.png"), FileIdentity.keyOf("/00/00/$other.png"))
        assertEquals("p:/files/cover.jpg", FileIdentity.keyOf("https://host/files/cover.jpg?x=1"))
        assertNull(FileIdentity.keyOf(""))
        assertNull(FileIdentity.keyOf("https://host/"))
    }

    @Test
    fun `post keys follow the chosen kinds and merge the cover into the attachments`() {
        val png = "/3f/1a/$hash.png"
        val zip = "/aa/bb/${"a".repeat(64)}.zip"
        val post = PostDomain.default().copy(
            file = FileDomain(name = "cover.png", path = png),
            attachments = listOf(
                AttachmentDomain(server = null, path = png, name = "cover.png"),
                AttachmentDomain(server = null, path = zip, name = "pack.zip"),
            ),
        )
        assertEquals(setOf("h:$hash"), post.fileKeys(setOf(PawFileKind.IMAGE)))
        assertEquals(2, post.fileKeys(PawFileKind.ALL).size)
        assertEquals(2, FileIdentity.keysOf(post).size)
    }
}
