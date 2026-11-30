package su.afk.kemonos.browseextract.files

/**
 * Format family of a file, judged by its extension.
 *
 * The families are what the list colours and the viewer care about. The
 * format filter itself works on the real extensions found in the folder,
 * so a folder that holds both .jpg and .png can still be narrowed to one.
 */
enum class FormatFamily {
    IMAGE,
    GIF,
    VIDEO,
    AUDIO,
    ARCHIVE,
    /** Layered art sources: psd, clip, sai, kra and similar. */
    ART_SOURCE,
    DOCUMENT,
    TEXT,
    OTHER;

    companion object {
        fun of(extension: String): FormatFamily = when (extension.lowercase()) {
            "gif" -> GIF
            in IMAGE_EXT -> IMAGE
            in VIDEO_EXT -> VIDEO
            in AUDIO_EXT -> AUDIO
            in ARCHIVE_EXT -> ARCHIVE
            in ART_EXT -> ART_SOURCE
            in DOCUMENT_EXT -> DOCUMENT
            in TEXT_EXT -> TEXT
            else -> OTHER
        }

        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif", "jfif")
        private val VIDEO_EXT = setOf("mp4", "m4v", "mov", "webm", "avi", "wmv", "flv", "mpeg", "mpg", "3gp", "mkv")
        private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus")
        private val ARCHIVE_EXT = setOf("zip", "rar", "7z")
        private val ART_EXT = setOf("psd", "psb", "clip", "sai", "sai2", "kra", "mdp", "xcf", "ai")
        private val DOCUMENT_EXT = setOf("pdf", "epub")
        private val TEXT_EXT = setOf("txt", "md", "html", "htm", "json")
    }
}

/** Lower-case extension without the dot, or "" when there is none. */
fun extensionOf(name: String): String {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return ""
    val ext = name.substring(dot + 1)
    return if (ext.length <= 6 && ext.all(Char::isLetterOrDigit)) ext.lowercase() else ""
}
