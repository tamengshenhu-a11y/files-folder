package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.pawchive.home.INDEX_LETTERS
import su.afk.kemonos.pawchive.home.indexLetter
import su.afk.kemonos.pawchive.home.indexLetterAt

class CreatorIndexTest {

    @Test
    fun latinUsesTheFirstLetterAndFoldsAccents() {
        assertEquals('S', indexLetter("Sakura"))
        assertEquals('A', indexLetter("  alice"))
        assertEquals('E', indexLetter("Éclair"))
        assertEquals('B', indexLetter("Ｂlue"))
    }

    @Test
    fun hiraganaUsesHepburnInitials() {
        assertEquals('A', indexLetter("あかり"))
        assertEquals('K', indexLetter("か"))
        assertEquals('S', indexLetter("しおり"))
        assertEquals('C', indexLetter("ちひろ"))
        assertEquals('T', indexLetter("つかさ"))
        assertEquals('F', indexLetter("ふぶき"))
        assertEquals('N', indexLetter("ん"))
        assertEquals('O', indexLetter("を"))
        assertEquals('W', indexLetter("わ"))
    }

    @Test
    fun katakanaMatchesHiragana() {
        assertEquals('A', indexLetter("アキラ"))
        assertEquals('K', indexLetter("カ"))
        assertEquals('S', indexLetter("シ"))
        assertEquals('C', indexLetter("チ"))
        assertEquals('S', indexLetter("ｼ"))
    }

    @Test
    fun voicedAndSmallKanaKeepTheBaseConsonant() {
        assertEquals('G', indexLetter("が"))
        assertEquals('J', indexLetter("じ"))
        assertEquals('J', indexLetter("ぢ"))
        assertEquals('Z', indexLetter("ざ"))
        assertEquals('Z', indexLetter("づ"))
        assertEquals('D', indexLetter("だ"))
        assertEquals('B', indexLetter("ば"))
        assertEquals('P', indexLetter("ぱ"))
        assertEquals('K', indexLetter("きゃ"))
        assertEquals('S', indexLetter("しゃ"))
        assertEquals('C', indexLetter("ちゃ"))
        assertEquals('J', indexLetter("じゃ"))
        assertEquals('J', indexLetter("ジャ"))
        assertEquals('S', indexLetter("っさ"))
        assertEquals('C', indexLetter("っち"))
        assertEquals('A', indexLetter("ぁ"))
        assertEquals('G', indexLetter("\uFF76\uFF9E"))
    }

    @Test
    fun numbersAndSymbolsGoToHash() {
        assertEquals('#', indexLetter("123"))
        assertEquals('#', indexLetter("★star"))
        assertEquals('#', indexLetter(""))
        assertEquals('#', indexLetter("   "))
    }

    @Test
    fun knownKanjiUseOneReadingAndUnknownKanjiGoToHash() {
        assertEquals('T', indexLetter("田中"))
        assertEquals('Y', indexLetter("山本"))
        assertEquals('S', indexLetter("桜"))
        assertEquals('N', indexLetter("日本"))
        // 鬱 is not in the small reading table: a kanji has no reading by itself.
        assertEquals('#', indexLetter("鬱"))
        // 太田 is read ōta, but only the first character's basic reading (ta) is used.
        assertEquals('T', indexLetter("太田"))
    }

    @Test
    fun scrubPositionWalksHashThenTheAlphabet() {
        assertEquals('#', INDEX_LETTERS.first())
        assertEquals('Z', INDEX_LETTERS.last())
        assertEquals('#', indexLetterAt(0f))
        assertEquals('A', indexLetterAt(1f / INDEX_LETTERS.size))
        assertEquals('Z', indexLetterAt(0.999f))
    }
}
