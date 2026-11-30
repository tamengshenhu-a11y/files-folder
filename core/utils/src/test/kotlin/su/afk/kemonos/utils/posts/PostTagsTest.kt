package su.afk.kemonos.utils.posts

import org.junit.Assert.assertEquals
import org.junit.Test

class PostTagsTest {

    @Test
    fun `leaves a plain list alone`() {
        assertEquals(
            listOf("VirtualYouTuber", "星街すいせい"),
            PostTags.normalize(listOf("VirtualYouTuber", "星街すいせい")),
        )
    }

    @Test
    fun `unwraps the array literal some mirrors send as one string`() {
        assertEquals(
            listOf("VirtualYouTuber", "星街すいせい"),
            PostTags.normalize(listOf("{VirtualYouTuber,星街すいせい}")),
        )
    }

    @Test
    fun `keeps a comma that belongs to the tag itself`() {
        assertEquals(
            listOf("a,b", "c"),
            PostTags.normalize(listOf("""{"a,b",c}""")),
        )
    }

    @Test
    fun `honours the backslash escape inside a quoted element`() {
        assertEquals(
            listOf("""say "hi""""),
            PostTags.normalize(listOf("""{"say \"hi\""}""")),
        )
    }

    @Test
    fun `drops empties, nulls and repeats`() {
        assertEquals(
            listOf("one"),
            PostTags.normalize(listOf("{one,NULL,,one}")),
        )
    }

    @Test
    fun `an empty literal yields nothing`() {
        assertEquals(emptyList<String>(), PostTags.normalize(listOf("{}")))
    }
}
