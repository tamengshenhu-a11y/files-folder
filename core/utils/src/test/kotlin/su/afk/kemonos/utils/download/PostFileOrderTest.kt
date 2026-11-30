package su.afk.kemonos.utils.download

import org.junit.Assert.assertEquals
import org.junit.Test

class PostFileOrderTest {

    private fun entry(name: String, insideZip: Boolean, position: Int) =
        PostFileEntry(fileName = name, insideZip = insideZip, positionInPost = position, payload = name)

    @Test
    fun `groups follow the outside-inside alternation per kind`() {
        val sorted = PostFileOrder.sort(
            listOf(
                entry("clip.mp4", insideZip = false, position = 0),
                entry("inner.png", insideZip = true, position = 0),
                entry("cover.jpg", insideZip = false, position = 1),
                entry("inner.mp4", insideZip = true, position = 1),
                entry("notes.txt", insideZip = false, position = 2),
                entry("scan.pdf", insideZip = false, position = 3),
                entry("inner.psd", insideZip = true, position = 2),
            )
        ).map { it.payload }

        assertEquals(
            listOf(
                /** картинки вне архива, затем внутри */
                "cover.jpg",
                "inner.png",
                /** видео вне архива, затем внутри */
                "clip.mp4",
                "inner.mp4",
                /** прочее вне архива, затем внутри */
                "scan.pdf",
                "inner.psd",
                /** текст — последним */
                "notes.txt",
            ),
            sorted,
        )
    }

    @Test
    fun `inside one group order follows the position in the post`() {
        val sorted = PostFileOrder.sort(
            listOf(
                entry("c.png", insideZip = false, position = 2),
                entry("a.png", insideZip = false, position = 0),
                entry("b.png", insideZip = false, position = 1),
            )
        ).map { it.payload }

        assertEquals(listOf("a.png", "b.png", "c.png"), sorted)
    }

    @Test
    fun `extension decides the kind`() {
        assertEquals(PostFileKind.IMAGE, PostFileKind.of("a.WEBP"))
        assertEquals(PostFileKind.VIDEO, PostFileKind.of("a.mkv"))
        assertEquals(PostFileKind.OTHER, PostFileKind.of("a.psd"))
        assertEquals(PostFileKind.REST, PostFileKind.of("a.txt"))
        assertEquals(PostFileKind.REST, PostFileKind.of("noextension"))
    }

    @Test
    fun `file name follows the agreed scheme`() {
        assertEquals(
            "0018_20260801_July set_02.png",
            DownloadFileName.build(
                postIndex = 18,
                published = "2026-08-01T09:00:00",
                title = "July set",
                fileIndex = 2,
                originalName = "raw.png",
                url = "https://example.com/a.png",
            ),
        )
    }

    @Test
    fun `folder name repeats the file scheme without an extension`() {
        assertEquals(
            "0018_20260801_July set_bonus_02",
            DownloadFileName.folder(
                postIndex = 18,
                published = "2026-08-01T09:00:00",
                title = "July set",
                zipName = "bonus.zip",
                zipIndex = 2,
            ),
        )
    }
}
