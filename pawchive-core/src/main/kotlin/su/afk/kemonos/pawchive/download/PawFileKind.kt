package su.afk.kemonos.pawchive.download

import su.afk.kemonos.utils.file.extensionOrNull

/**
 * Виды файлов, которые пользователь отмечает перед загрузкой.
 *
 * GIF отделён от картинок: по расширению это картинка, но забирают их отдельно.
 * Всё, чего нет в этом списке, не скачивается.
 */
enum class PawFileKind {
    IMAGE,
    VIDEO,
    GIF,
    ZIP,
    RAR,
    SEVEN_Z;

    companion object {
        val ALL: Set<PawFileKind> = PawFileKind.entries.toSet()

        fun classify(fileName: String?, url: String): PawFileKind? {
            val extension = (fileName?.extensionOrNull() ?: url.extensionOrNull())
                ?.lowercase()
                ?: return null

            return when (extension) {
                "gif" -> GIF
                "zip" -> ZIP
                "rar" -> RAR
                "7z" -> SEVEN_Z
                in IMAGE_EXTENSIONS -> IMAGE
                in VIDEO_EXTENSIONS -> VIDEO
                else -> null
            }
        }

        private val IMAGE_EXTENSIONS =
            setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif")

        private val VIDEO_EXTENSIONS =
            setOf("mp4", "m4v", "mov", "webm", "avi", "wmv", "flv", "mpeg", "mpg", "3gp", "mkv")
    }
}
