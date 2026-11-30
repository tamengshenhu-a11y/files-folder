package su.afk.kemonos.utils.download

/** Что за файл, с точки зрения порядка нумерации. */
enum class PostFileKind {
    IMAGE,
    VIDEO,

    /** Всё остальное, кроме текста: pdf, psd, звук и т.п. */
    OTHER,

    /** Текст и то, что не удалось определить: нумеруется последним, порядок не важен. */
    REST,
    ;

    companion object {
        private val IMAGE_EXT = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "heic", "heif", "jfif", "tif", "tiff",
        )

        private val VIDEO_EXT = setOf(
            "mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "ts", "m2ts", "mpg", "mpeg",
        )

        private val REST_EXT = setOf("txt")

        fun of(fileName: String): PostFileKind {
            val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()

            return when (ext) {
                in IMAGE_EXT -> IMAGE
                in VIDEO_EXT -> VIDEO
                "" -> REST
                in REST_EXT -> REST
                else -> OTHER
            }
        }
    }
}

/**
 * Один файл поста в очереди нумерации.
 *
 * @param positionInPost позиция в исходном порядке: внутри одной группы файлы
 *        нумеруются сверху вниз так, как они идут в посте (а для содержимого
 *        архива — так, как они идут в архиве).
 */
data class PostFileEntry<T>(
    val fileName: String,
    val insideZip: Boolean,
    val positionInPost: Int,
    val payload: T,
)

/**
 * Порядок нумерации файлов поста.
 *
 * Группы чередуют «снаружи архива» и «внутри архива» по типу содержимого,
 * поэтому пронумеровать файлы можно только после распаковки: количество
 * картинок в архиве сдвигает номер первого видео, лежащего рядом с архивом.
 */
object PostFileOrder {

    /**
     * @return тот же список, отсортированный по правилам нумерации.
     *         Индекс файла — его позиция в результате, начиная с 1.
     */
    fun <T> sort(entries: List<PostFileEntry<T>>): List<PostFileEntry<T>> =
        entries.sortedWith(
            compareBy(
                { rankOf(kind = PostFileKind.of(it.fileName), insideZip = it.insideZip) },
                { it.positionInPost },
            )
        )

    /**
     * Ранг группы:
     * картинки вне архива → картинки в архиве → видео вне → видео в архиве →
     * прочее вне → прочее в архиве → текст и неопознанное.
     */
    private fun rankOf(kind: PostFileKind, insideZip: Boolean): Int {
        val inside = if (insideZip) 1 else 0

        return when (kind) {
            PostFileKind.IMAGE -> IMAGE_BASE + inside
            PostFileKind.VIDEO -> VIDEO_BASE + inside
            PostFileKind.OTHER -> OTHER_BASE + inside

            /** Внутри архива или снаружи — для текста не различаем: порядок не задан. */
            PostFileKind.REST -> REST_RANK
        }
    }

    private const val IMAGE_BASE = 0
    private const val VIDEO_BASE = 2
    private const val OTHER_BASE = 4
    private const val REST_RANK = 6
}
