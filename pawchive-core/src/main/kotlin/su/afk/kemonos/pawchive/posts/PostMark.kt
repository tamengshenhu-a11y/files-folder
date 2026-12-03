package su.afk.kemonos.pawchive.posts

/**
 * Отметка поста в списке: сколько скачано из того, что вообще можно скачать.
 *
 * @param total файлы, которые скачать можно, — скачанные и ещё нет.
 * @param unavailable файлы, которых у источника нет ([su.afk.kemonos.pawchive.download.PawUnavailableFiles]):
 * в [total] не входят, поэтому пост без них считается скачанным целиком.
 */
data class PostMark(val have: Int, val total: Int, val unavailable: Int = 0) {
    /** Скачивать больше нечего. */
    val complete: Boolean get() = have >= total

    companion object {
        /**
         * @param keys ключи файлов поста выбранных видов.
         * @param downloaded отмечен ли файл скачанным. Скачанный остаётся
         * скачанным, даже если источник потом его удалил.
         * @return null — у поста ничего не скачано и ничего не списано: отметки нет.
         */
        fun of(keys: Set<String>, downloaded: (String) -> Boolean, gone: Set<String>): PostMark? {
            var have = 0
            var total = 0
            var unavailable = 0
            keys.forEach { key ->
                when {
                    downloaded(key) -> {
                        have++
                        total++
                    }
                    key in gone -> unavailable++
                    else -> total++
                }
            }
            return if (have == 0 && unavailable == 0) null else PostMark(have, total, unavailable)
        }
    }
}
