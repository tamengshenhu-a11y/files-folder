package su.afk.kemonos.utils.posts

/**
 * Метки поста приходят от источника в двух видах.
 *
 * Часть зеркал отдаёт обычный список строк, а часть — то, что лежит у них в
 * базе: литерал массива PostgreSQL одной строкой, `{VirtualYouTuber,звезда}`.
 * Gson вторую форму не разбирает, а молча кладёт целиком одним элементом, и
 * метка «звезда» не совпадает ни с чем, потому что на деле это
 * `{VirtualYouTuber,звезда}`.
 *
 * Разбор делается здесь, на входе в домен, чтобы дальше по приложению метка
 * всегда означала метку.
 */
object PostTags {

    /** Приводит к списку меток любую из двух форм. */
    fun normalize(raw: List<String>): List<String> =
        raw.flatMap { element ->
            if (element.looksLikeArrayLiteral()) parseArrayLiteral(element) else listOf(element)
        }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(NULL_ELEMENT, ignoreCase = true) }
            .distinct()

    private fun String.looksLikeArrayLiteral(): Boolean {
        val trimmed = trim()
        return trimmed.length >= 2 && trimmed.startsWith('{') && trimmed.endsWith('}')
    }

    /**
     * `{a,b,"c,d"}` -> `a`, `b`, `c,d`.
     *
     * Кавычки в этом литерале не украшение: в них заворачивают элемент, внутри
     * которого есть запятая или фигурная скобка, и внутри них работает
     * экранирование обратной косой. Разделять простым split нельзя — метка с
     * запятой развалилась бы надвое.
     */
    private fun parseArrayLiteral(literal: String): List<String> {
        val body = literal.trim().removeSurrounding("{", "}")
        if (body.isBlank()) return emptyList()

        val items = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        var escaped = false

        body.forEach { char ->
            when {
                escaped -> {
                    current.append(char)
                    escaped = false
                }

                char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted

                char == ',' && !quoted -> {
                    items += current.toString()
                    current.setLength(0)
                }

                else -> current.append(char)
            }
        }

        items += current.toString()
        return items
    }

    /** Так PostgreSQL пишет отсутствующий элемент. */
    private const val NULL_ELEMENT = "NULL"
}
