package su.afk.kemonos.utils.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipPasswordCandidatesTest {

    /**
     * Тело поста приходит разметкой. Пароль прежде выходил из неё вместе с
     * тегом — и не подходил ни к чему.
     */
    @Test
    fun `takes the password out of html without the tag`() {
        val html = "<p>ダウンロードはこちら</p><p>パスワード：abcd1234<br />お楽しみください</p>"

        assertTrue("abcd1234" in ZipPasswordCandidates.from(listOf(html)))
    }

    /** Вся разметка в одну строку — правило «пароль отдельной строкой» молчало. */
    @Test
    fun `sees a password put on a line of its own inside html`() {
        val html = "<div>解凍パス<br>Hy7kQ2mn<br>よろしく</div>"

        assertTrue("Hy7kQ2mn" in ZipPasswordCandidates.from(listOf(html)))
    }

    /** Хвост фразы прилипал к паролю: «pass: abcd です」. */
    @Test
    fun `drops the punctuation stuck to the password`() {
        val found = ZipPasswordCandidates.from(listOf("パスワード：「secret99」。"))

        assertTrue("secret99" in found)
    }

    /** Японская раскладка ставит полноширинные знаки незаметно. */
    @Test
    fun `offers a half width form of a full width password`() {
        val found = ZipPasswordCandidates.from(listOf("password：ｐａｓｓ１２３４"))

        assertTrue("pass1234" in found)
    }

    /** Подписанные — первыми: перебор наугад дороже. */
    @Test
    fun `puts labelled candidates before loose lines`() {
        val text = "someline1234\nパスワード: theRealOne\nanotherline99"

        assertEquals("theRealOne", ZipPasswordCandidates.from(listOf(text)).first())
    }

    @Test
    fun `plain text without markup still works`() {
        val found = ZipPasswordCandidates.from(listOf("pass: 1234abcd"))

        assertTrue("1234abcd" in found)
    }

    /** Ровно то, что пишет разбираемый автор: подпись, пробелы вокруг двоеточия. */
    @Test
    fun `takes the password out of a bare line with spaces around the colon`() {
        val found = ZipPasswordCandidates.from(listOf("jpg password : q7v3t"))

        assertEquals("q7v3t", found.first())
    }

    @Test
    fun `takes the short form too`() {
        assertEquals("m4z8w", ZipPasswordCandidates.from(listOf("pass : m4z8w")).first())
    }

    /** Самая частая подпись: прежде паролем выходило «ワード：…». */
    @Test
    fun `reads the full unpack password label`() {
        assertEquals("upd8pass", ZipPasswordCandidates.from(listOf("解凍パスワード：upd8pass")).first())
        assertEquals(
            "upd8pass",
            ZipPasswordCandidates.from(listOf("<p>テスト用の投稿です。</p><p>解凍パスワード：upd8pass</p>")).first(),
        )
    }

    @Test
    fun `reads a password introduced with wa`() {
        assertEquals("secret", ZipPasswordCandidates.from(listOf("パスワードは「secret」です")).first())
        assertEquals("abcd1234", ZipPasswordCandidates.from(listOf("パスワードは abcd1234 です")).first())
    }

    @Test
    fun `reads an unpack label and a quoted password`() {
        val labeled = ZipPasswordCandidates.from(listOf("解凍パス: secret-1"))
        val quoted = ZipPasswordCandidates.from(listOf("PW: \"quoted pass\""))
        val brackets = ZipPasswordCandidates.from(listOf("パスワード 「mimi2」"))

        assertEquals("secret-1", labeled.first())
        assertEquals("quoted pass", quoted.first())
        assertEquals("mimi2", brackets.first())
    }

    @Test
    fun `reads a password from a comment next to the word`() {
        val found = ZipPasswordCandidates.from(
            listOf("title\npass: alpha-9\nコメント: password beta_2"),
        )

        assertEquals("alpha-9", found.first())
        assertTrue("beta_2" in found)
    }

    @Test
    fun `no text means no candidates`() {
        assertTrue(ZipPasswordCandidates.from(listOf("", "   ")).isEmpty())
    }
}
