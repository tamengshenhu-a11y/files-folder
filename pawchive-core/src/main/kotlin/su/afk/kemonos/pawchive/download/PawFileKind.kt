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
    SEVEN_Z,

    /**
     * Не тип файла, а откуда: ссылки Google Drive в тексте поста. Файлы по
     * ним берутся все, какого бы типа ни были ([classify] его не возвращает).
     */
    DRIVE;

    companion object {
        val ALL: Set<PawFileKind> = PawFileKind.entries.toSet()

        /** Что показать в выборе: Drive — только там, где его умеют качать. */
        fun choices(driveSupported: Boolean): List<PawFileKind> =
            if (driveSupported) entries else entries.filter { it != DRIVE }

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

/** Архив: для распаковки ему нужен текст поста (пароль). */
fun PawFileKind.isArchive(): Boolean =
    this == PawFileKind.ZIP || this == PawFileKind.RAR || this == PawFileKind.SEVEN_Z
