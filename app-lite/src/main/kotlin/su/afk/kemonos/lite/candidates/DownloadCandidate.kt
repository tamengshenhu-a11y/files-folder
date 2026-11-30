package su.afk.kemonos.lite.candidates

import su.afk.kemonos.utils.file.extensionOrNull

/** Вид файла: по нему и выбирают, что забрать. */
enum class CandidateKind {
    IMAGE,
    VIDEO,
    GIF,
    ZIP,
    RAR,
    OTHER;

    companion object {

        /**
         * GIF отделён от картинок намеренно.
         *
         * По расширению это картинка, но забирают их обычно отдельно — и
         * весят они иначе. Здесь это самостоятельный вид, а не подвид.
         */
        fun of(fileName: String?, url: String): CandidateKind {
            val extension = (fileName?.extensionOrNull() ?: url.extensionOrNull())
                ?.lowercase()
                ?: return OTHER

            return when (extension) {
                "gif" -> GIF
                "zip", "7z" -> ZIP
                "rar" -> RAR
                in IMAGE_EXTENSIONS -> IMAGE
                in VIDEO_EXTENSIONS -> VIDEO
                else -> OTHER
            }
        }

        private val IMAGE_EXTENSIONS =
            setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif")

        private val VIDEO_EXTENSIONS =
            setOf("mp4", "m4v", "mov", "webm", "avi", "wmv", "flv", "mpeg", "mpg", "3gp", "mkv")
    }
}

/**
 * Один файл, который можно забрать.
 *
 * Имя собирается той же схемой, что и в основном приложении, чтобы файлы
 * обеих сборок ложились в папку автора одинаково и не плодили дублей.
 */
data class DownloadCandidate(
    val url: String,
    val sourceName: String?,
    val fileName: String,
    val kind: CandidateKind,
    val postId: String,
    val postTitle: String?,
    val postPublished: String?,
    val postIndex: Int,
    val fileIndex: Int,
)
