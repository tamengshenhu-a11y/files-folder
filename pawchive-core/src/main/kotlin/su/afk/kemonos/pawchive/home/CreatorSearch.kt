package su.afk.kemonos.pawchive.home

import su.afk.kemonos.domain.models.creator.FavoriteArtist
import java.text.Normalizer

/**
 * Поиск в списке избранных: по имени, номеру и сервису автора.
 *
 * Не различает регистр, ширину знаков (ＡＢＣ и ABC, ﾊﾑ и ハム), хирагану и
 * катакану (はむ находит ハムスタジオ), латинские диакритики (cafe находит
 * Café) и разделители (hamustudio находит hamu_studio). Несколько слов через
 * пробел — найтись должны все, в любом порядке.
 *
 * Порядок списка не меняется: найденные остаются там, куда их поставила
 * выбранная сортировка.
 */
fun filterCreators(creators: List<FavoriteArtist>, query: String): List<FavoriteArtist> {
    val terms = searchTerms(query)
    if (terms.isEmpty()) return creators
    return creators.filter { creator -> matches(creator, terms) }
}

/** Слова запроса после приведения ([normalizeForSearch]); пусто — запроса нет. */
fun searchTerms(query: String): List<String> =
    normalizeForSearch(query).split(' ').filter { it.isNotEmpty() }

private fun matches(creator: FavoriteArtist, terms: List<String>): Boolean {
    val text = normalizeForSearch(listOf(creator.name, creator.id, creator.service).joinToString(" "))
    val compact = text.replace(" ", "")
    return terms.all { term -> term in text || term in compact }
}

/**
 * Текст, в котором ищут: ширина знаков и составные знаки — по NFKC,
 * латинские диакритики сняты (знаки звонкости каны — нет: が остаётся が),
 * строчные, катакана — хираганой, разделители — пробелом.
 */
fun normalizeForSearch(raw: String): String {
    val wide = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val bare = Normalizer.normalize(wide, Normalizer.Form.NFD).filterNot { it in LATIN_MARKS }
    val text = Normalizer.normalize(bare, Normalizer.Form.NFC).lowercase()
    val folded = buildString(text.length) {
        text.forEach { c ->
            append(
                when {
                    c in KATAKANA -> (c.code - KATAKANA_OFFSET).toChar()
                    c.isWhitespace() || c in SEPARATORS -> ' '
                    else -> c
                }
            )
        }
    }
    return folded.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
}

private val LATIN_MARKS = '̀'..'ͯ'
private val KATAKANA = 'ァ'..'ヶ'
private const val KATAKANA_OFFSET = 0x60
private const val SEPARATORS = "_-.・/|:,、。·"
