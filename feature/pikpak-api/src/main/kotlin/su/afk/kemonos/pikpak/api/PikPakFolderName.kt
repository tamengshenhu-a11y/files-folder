package su.afk.kemonos.pikpak.api

/**
 * Имя папки автора в облаке.
 *
 * Живёт в api-модуле, а не рядом с остальными путями: экраны списков сверяют
 * с ним имена авторов, и вторая копия правил рано или поздно разошлась бы с
 * той, по которой папки создаются.
 */
object PikPakFolderName {

    private const val MAX_LEN = 50
    private val FORBIDDEN = Regex("""[\\/:*?"<>|]""")

    fun of(creatorName: String?): String =
        creatorName.orEmpty()
            .replace(FORBIDDEN, "_")
            .replace(Regex("""[.…]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(MAX_LEN)
            .trim()
}
