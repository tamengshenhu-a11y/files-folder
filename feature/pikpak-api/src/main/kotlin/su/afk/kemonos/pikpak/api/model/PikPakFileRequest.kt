package su.afk.kemonos.pikpak.api.model

/** Один файл поста, который нужно перенести в PikPak. */
data class PikPakFileRequest(
    val url: String,
    val fileName: String?,
)

/**
 * Пост целиком: файлы плюс метаданные, из которых строится путь в облаке.
 *
 * [siteSlug] и [service] нужны не для логики, а для человекочитаемой папки
 * и для того, чтобы очередь можно было отфильтровать по источнику.
 */
data class PikPakPostRequest(
    val siteSlug: String,
    val service: String,
    val creatorName: String?,
    val postId: String,
    val postTitle: String?,

    /** Номер поста в ленте автора, начиная с 1. null — пост переносят поштучно. */
    val postIndex: Int? = null,

    /** Дата публикации: попадает в имя файла. */
    val postPublished: String? = null,

    /**
     * Текст поста: из него подбирается пароль к архивам — авторы
     * почти всегда пишут его рядом со ссылкой.
     */
    val postText: String? = null,

    val files: List<PikPakFileRequest>,
)

/** Результат постановки в очередь: сколько реально добавилось. */
data class PikPakEnqueueResult(
    val enqueued: Int,
    val skipped: Int,
) {
    val total: Int get() = enqueued + skipped
}
