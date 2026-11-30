package su.afk.kemonos.utils.download

/**
 * Кандидаты в пароль архива, вытащенные из текста.
 *
 * Пароль у таких постов почти всегда написан рядом с ссылкой — в теле поста
 * или в приложенном текстовом файле. Формат не стандартизован, поэтому берём
 * сначала явные подписи («pass: ...»), а затем отдельные «словоподобные»
 * строки, которые вообще могут быть паролем.
 */
object ZipPasswordCandidates {

    /**
     * "pass: 1234", "PW = abcd", "パスワード：ひみつ", "解凍パスワード：…",
     * "パスワードは「…」です" и подобное.
     *
     * «解凍パスワード» — самая частая подпись, и прежде «解凍パス» съедала
     * её начало: паролем выходило «ワード：…».
     */
    private val LABELED = Regex(
        """(?:pass(?:word)?|pwd?|key|パス(?:ワード)?|暗証番号|解凍パス(?:ワード)?)\s*(?:は)?\s*[:：=＝]?\s*(?:"([^"]{2,64})"|'([^']{2,64})'|「([^」]{2,64})」|([^\s\r\n"']{2,64}))""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Отдельная короткая строка без пробелов: часто пароль пишут просто
     * отдельной строкой под ссылкой.
     */
    private val STANDALONE = Regex("""^[A-Za-z0-9!-/:-@\[-`{-~]{4,32}$""")

    /** Теги, за которыми в теле поста прячется перевод строки. */
    private val BREAKS = Regex("""(?i)<\s*(br|/p|/div|/li|/h[1-6])\s*/?\s*>""")
    private val TAGS = Regex("""<[^>]*>""")

    /**
     * Хвост, прилипающий к паролю в тексте: «パスワード：abcd です」.
     *
     * Скобки и кавычки сюда же — их ставят вокруг пароля с обеих сторон.
     */
    private const val TRIM_CHARS = "\"'「」【】（）()［］[]、。,.:：;；!！?？…・"

    private const val MAX_CANDIDATES = 60

    /**
     * @param sources текст поста, содержимое приложенных .txt и т.п.
     * @return кандидаты в порядке убывания правдоподобия, без повторов.
     */
    fun from(sources: List<String>): List<String> {
        val labeled = mutableListOf<String>()
        val standalone = mutableListOf<String>()

        sources.asSequence()
            .filter { it.isNotBlank() }
            .map(::asPlainText)
            .forEach { text ->
                LABELED.findAll(text).forEach { match ->
                    match.groupValues.drop(1)
                        .firstOrNull { it.isNotBlank() }
                        ?.trim()
                        ?.trim { it in TRIM_CHARS }
                        ?.takeIf { it.isNotBlank() }
                        ?.let(labeled::add)
                }

                text.lineSequence()
                    .map { it.trim().trim { c -> c in TRIM_CHARS } }
                    .filter { STANDALONE.matches(it) }
                    .forEach(standalone::add)
            }

        /** Явно подписанные идут первыми: наугад перебирать строки дороже. */
        return (labeled + standalone)
            .flatMap { listOf(it, it.halfWidth()) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(MAX_CANDIDATES)
    }

    /**
     * Тело поста приходит разметкой, а не текстом.
     *
     * Без этого «パスワード：abcd<br>» давало пароль вместе с тегом, а весь
     * текст оставался одной строкой — и правило «пароль отдельной строкой» не
     * срабатывало ни разу.
     */
    private fun asPlainText(source: String): String {
        if (!source.contains('<')) return source

        return source
            .replace(BREAKS, "\n")
            .replace(TAGS, " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
    }

    /**
     * Полноширинные знаки — в обычные.
     *
     * «ｐａｓｓ１２３４» и «pass1234» для архива разные строки, а для автора
     * поста это одно и то же: японская раскладка ставит первое незаметно.
     */
    private fun String.halfWidth(): String = buildString(length) {
        this@halfWidth.forEach { c ->
            append(
                when (c.code) {
                    in FULL_WIDTH_START..FULL_WIDTH_END -> (c.code - FULL_WIDTH_OFFSET).toChar()
                    IDEOGRAPHIC_SPACE -> ' '
                    else -> c
                }
            )
        }
    }

    private const val FULL_WIDTH_START = 0xFF01
    private const val FULL_WIDTH_END = 0xFF5E
    private const val FULL_WIDTH_OFFSET = 0xFEE0
    private const val IDEOGRAPHIC_SPACE = 0x3000
}
