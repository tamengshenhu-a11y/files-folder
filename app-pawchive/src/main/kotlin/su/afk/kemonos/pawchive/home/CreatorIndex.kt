package su.afk.kemonos.pawchive.home

import java.text.Normalizer

/**
 * Буква указателя для имени автора.
 *
 * Латиница — первая буква. Кана переводится по современному Хепбёрну, и берётся
 * первая латинская буква этой моры: し → shi → S, ち → chi → C, つ → tsu → T,
 * ふ → fu → F, じ → ji → J, を → o → O, ん → N. っ пропускается, ゃゅょ не меняют
 * согласную основы (ちゃ → C, しゃ → S, じゃ → J).
 *
 * Кандзи сами по себе чтения не несут. Для частых иероглифов здесь одна
 * обычная буква (чаще кун, иначе он): 田 → T, 山 → Y. Это не разбор всего имени
 * и не словарное чтение составных фамилий вроде 太田 (ō, а не ta). Нет в таблице —
 * под #.
 */
fun indexLetter(name: String): Char {
    val text = normalizeName(name).trimStart()
    if (text.isEmpty()) return '#'

    var i = 0
    while (i < text.length && isSokuon(text[i])) i++
    if (i >= text.length) return '#'

    val latin = latinLetter(text[i])
    if (latin != null) return latin

    if (isHiragana(text[i])) return kanaLetter(text, i)

    if (isKanji(text[i])) return KANJI_LETTER[text[i]] ?: '#'

    return '#'
}

/** Доля высоты 0..1 в букву колонки #, A–Z. */
fun indexLetterAt(fraction: Float, letters: List<Char> = INDEX_LETTERS): Char {
    if (letters.isEmpty()) return '#'
    val clamped = fraction.coerceIn(0f, 0.999f)
    return letters[(clamped * letters.size).toInt().coerceIn(0, letters.lastIndex)]
}

val INDEX_LETTERS: List<Char> = listOf('#') + ('A'..'Z').toList()

private fun normalizeName(raw: String): String = buildString(raw.length) {
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c in HALFWIDTH_KANA) {
            val (kana, consumed) = halfwidthKana(raw, i)
            append(kana)
            i += consumed
            continue
        }
        append(
            when (c) {
                in 'ァ'..'ン', 'ヴ' -> (c.code - KATAKANA_OFFSET).toChar()
                else -> c
            }
        )
        i++
    }
}

private fun latinLetter(c: Char): Char? {
    val folded = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        .firstOrNull { it !in '\u0300'..'\u036F' }
        ?: return null
    val upper = when (folded) {
        in 'a'..'z' -> folded.uppercaseChar()
        in 'A'..'Z' -> folded
        in 'ａ'..'ｚ' -> (folded.code - 0xFEE0).toChar().uppercaseChar()
        in 'Ａ'..'Ｚ' -> (folded.code - 0xFEE0).toChar()
        else -> return null
    }
    return upper
}

private fun kanaLetter(text: String, index: Int): Char {
    val base = text[index]
    val combo = text.getOrNull(index + 1)
    val key = if (combo != null && combo in YOON) "$base$combo" else base.toString()
    return KANA_LETTER[key] ?: KANA_LETTER[base.toString()] ?: '#'
}

private fun isHiragana(c: Char): Boolean = c in 'ぁ'..'ん' || c == 'ゔ'

private fun isKanji(c: Char): Boolean {
    val block = Character.UnicodeBlock.of(c)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
        block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
        block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
}

private fun isSokuon(c: Char): Boolean = c == 'っ' || c == 'ッ'

private const val KATAKANA_OFFSET = 'ァ'.code - 'ぁ'.code

private const val YOON = "ゃゅょ"

private val KANA_ROWS = listOf(
    "あいうえお" to "AIUEO",
    "かきくけこ" to "KKKKK",
    "さしすせそ" to "SSSSS",
    "たちつてと" to "TCTTT",
    "なにぬねの" to "NNNNN",
    "はひふへほ" to "HHFHH",
    "まみむめも" to "MMMMM",
    "やゆよ" to "YYY",
    "らりるれろ" to "RRRRR",
    "わをん" to "WON",
    "がぎぐげご" to "GGGGG",
    "ざじずぜぞ" to "ZJZZZ",
    "だぢづでど" to "DJZDD",
    "ばびぶべぼ" to "BBBBB",
    "ぱぴぷぺぽ" to "PPPPP",
    "ぁぃぅぇぉ" to "AIUEO",
    "ゃゅょ" to "YYY",
    "ゎ" to "W",
    "ゔ" to "V",
)

private val KANA_LETTER: Map<String, Char> = buildMap {
    for ((kana, letters) in KANA_ROWS) {
        kana.forEachIndexed { index, c -> put(c.toString(), letters[index]) }
    }
}

/**
 * Одна обычная буква на иероглиф. Нет морфологии: смотрится только первый знак.
 */
private val KANJI_LETTER: Map<Char, Char> = buildMap {
    val packed =
        "日N月T火H水M木K金K土T山Y川K田T中N本H人H子K女O男O力R口K目M手T足A" +
            "耳M心K生I白S黒K赤A青A花H草K林H森M石I空S海U天A名N前M後G高T小K大O" +
            "上U下S左S右M東H西N南M北K内U外S間M門M戸T家I寺T社S神K宮M島S崎S原H" +
            "野N池I谷T沢S井I岡O村M藤F佐S鈴S橋H松M竹T梅U桜S吉Y辺B渡W安A伊I阿A" +
            "加K久H保H郎R美M愛A香K奈N菜N織O姫H猫N狐K狼O兎U鳥T馬U龍R竜R虎T羽H" +
            "翼T光H明A希K望N夢Y恋K春H夏N秋A冬F雪Y雨A風K星H雲K雷R電D新S古F元M" +
            "正M清S太T助S介K平H近C遠E一I二N三M四Y五G六R七N八H九K十J百H千S" +
            "万M今I来R出D入N立T休Y体T気K犬I魚U牛U羊H虫M葉H実M果K里S町M浦U浜H" +
            "港M船F車K道M駅E尾O頭A顔K色I音O声K歌U文F字J書S絵E画G紙K筆F黄K緑M" +
            "紫M銀G銅D鉄T鋼H岩I砂S氷K茶C酒S肉N卵T城S国K王O玉T宝T剣K刀K弓Y矢Y" +
            "地C長N広H早H夜Y朝A夕Y年N時T友T物M事K世S代D命I学M校K語G話W"
    var i = 0
    while (i + 1 < packed.length) {
        put(packed[i], packed[i + 1])
        i += 2
    }
}

private const val HALFWIDTH_KANA = "ｦｧｨｩｪｫｬｭｮｯｰｱｲｳｴｵｶｷｸｹｺｻｼｽｾｿﾀﾁﾂﾃﾄﾅﾆﾇﾈﾉﾊﾋﾌﾍﾎﾏﾐﾑﾒﾓﾔﾕﾖﾗﾘﾙﾚﾛﾜﾝ"

private val HALFWIDTH_TO_HIRAGANA = mapOf(
    'ｦ' to 'を', 'ｧ' to 'ぁ', 'ｨ' to 'ぃ', 'ｩ' to 'ぅ', 'ｪ' to 'ぇ', 'ｫ' to 'ぉ',
    'ｬ' to 'ゃ', 'ｭ' to 'ゅ', 'ｮ' to 'ょ', 'ｯ' to 'っ', 'ｰ' to 'ー',
    'ｱ' to 'あ', 'ｲ' to 'い', 'ｳ' to 'う', 'ｴ' to 'え', 'ｵ' to 'お',
    'ｶ' to 'か', 'ｷ' to 'き', 'ｸ' to 'く', 'ｹ' to 'け', 'ｺ' to 'こ',
    'ｻ' to 'さ', 'ｼ' to 'し', 'ｽ' to 'す', 'ｾ' to 'せ', 'ｿ' to 'そ',
    'ﾀ' to 'た', 'ﾁ' to 'ち', 'ﾂ' to 'つ', 'ﾃ' to 'て', 'ﾄ' to 'と',
    'ﾅ' to 'な', 'ﾆ' to 'に', 'ﾇ' to 'ぬ', 'ﾈ' to 'ね', 'ﾉ' to 'の',
    'ﾊ' to 'は', 'ﾋ' to 'ひ', 'ﾌ' to 'ふ', 'ﾍ' to 'へ', 'ﾎ' to 'ほ',
    'ﾏ' to 'ま', 'ﾐ' to 'み', 'ﾑ' to 'む', 'ﾒ' to 'め', 'ﾓ' to 'も',
    'ﾔ' to 'や', 'ﾕ' to 'ゆ', 'ﾖ' to 'よ',
    'ﾗ' to 'ら', 'ﾘ' to 'り', 'ﾙ' to 'る', 'ﾚ' to 'れ', 'ﾛ' to 'ろ',
    'ﾜ' to 'わ', 'ﾝ' to 'ん',
)

private val DAKUTEN = mapOf(
    'か' to 'が', 'き' to 'ぎ', 'く' to 'ぐ', 'け' to 'げ', 'こ' to 'ご',
    'さ' to 'ざ', 'し' to 'じ', 'す' to 'ず', 'せ' to 'ぜ', 'そ' to 'ぞ',
    'た' to 'だ', 'ち' to 'ぢ', 'つ' to 'づ', 'て' to 'で', 'と' to 'ど',
    'は' to 'ば', 'ひ' to 'び', 'ふ' to 'ぶ', 'へ' to 'べ', 'ほ' to 'ぼ',
    'う' to 'ゔ',
)

private val HANDAKUTEN = mapOf(
    'は' to 'ぱ', 'ひ' to 'ぴ', 'ふ' to 'ぷ', 'へ' to 'ぺ', 'ほ' to 'ぽ',
)

private fun halfwidthKana(text: String, index: Int): Pair<Char, Int> {
    val base = HALFWIDTH_TO_HIRAGANA[text[index]] ?: text[index]
    val mark = text.getOrNull(index + 1)
    val voiced = when (mark) {
        '\uFF9E' -> DAKUTEN[base]
        '\uFF9F' -> HANDAKUTEN[base]
        else -> null
    }
    return if (voiced != null) voiced to 2 else base to 1
}
