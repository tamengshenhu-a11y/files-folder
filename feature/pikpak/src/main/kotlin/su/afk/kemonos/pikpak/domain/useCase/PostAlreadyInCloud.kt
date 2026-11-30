package su.afk.kemonos.pikpak.domain.useCase

import su.afk.kemonos.pikpak.domain.repository.IPikPakDriveRepository
import su.afk.kemonos.utils.download.DownloadFileName
import javax.inject.Inject

/**
 * Пост целиком уже лежит в облачной папке.
 *
 * Имя файла целиком известно только после распаковки архивов, но его начало —
 * номер поста, дата и заголовок — известно из ленты. По нему пост опознаётся
 * в папке ещё до первого скачанного байта.
 */
internal class PostAlreadyInCloud @Inject constructor(
    private val drive: IPikPakDriveRepository,
) {

    /**
     * @param sourceCount сколько вложений у поста в ленте.
     * @return true, если пост можно пропустить целиком.
     */
    suspend operator fun invoke(
        remotePath: String,
        postIndex: Int?,
        published: String?,
        title: String?,
        sourceCount: Int,
    ): Boolean {
        if (remotePath.isBlank() || sourceCount <= 0) return false

        val prefix = DownloadFileName.prefix(
            postIndex = postIndex,
            published = published,
            title = title,
        )

        /** Слепок папки читается из базы: сюда сеть не нужна. */
        val names = runCatching { drive.namesWithPrefix(remotePath, prefix) }
            .getOrDefault(emptyList())

        /**
         * Распаковка архива только увеличивает число файлов, поэтому «найдено
         * не меньше, чем вложений» — надёжная нижняя граница.
         */
        if (names.size < sourceCount) return false

        return numbersAreContiguous(names)
    }

    /**
     * Номера файлов идут подряд начиная с первого.
     *
     * У поста, брошенного на середине, в нумерации зияет дыра — такой пост
     * пропускать нельзя, его надо добрать.
     */
    private fun numbersAreContiguous(names: List<String>): Boolean {
        val numbers = names
            .mapNotNull {
                it.substringBeforeLast('.')
                    .substringAfterLast('_')
                    /** Содержимое распакованного архива: `_02(001)` — тот же номер два. */
                    .substringBefore('(')
                    .toIntOrNull()
            }
            .toSortedSet()

        if (numbers.isEmpty()) return false

        return numbers.first() == 1 && numbers.last() == numbers.size
    }
}
