package su.afk.kemonos.pawchive.home

import su.afk.kemonos.domain.models.creator.FavoriteArtist

/**
 * Порядок списка избранных.
 *
 * Даты обновления у автора есть: это [FavoriteArtist.updated]. Отдельного
 * времени «добавлен в избранное» API не отдаёт, только растущий [FavoriteArtist.favedSeq].
 * Больший номер — добавлен позже. Так же избранное сортирует основная сборка.
 */
enum class CreatorSort {
    UPDATED_NEWEST,
    UPDATED_OLDEST,
    FAVORITED_NEWEST,
    FAVORITED_OLDEST,
}

fun sortCreators(creators: List<FavoriteArtist>, sort: CreatorSort): List<FavoriteArtist> {
    val name = compareBy<FavoriteArtist> { it.name.lowercase() }
        .thenBy { it.service }
        .thenBy { it.id }

    return when (sort) {
        CreatorSort.UPDATED_NEWEST -> creators.sortedWith(
            compareByDescending<FavoriteArtist> { it.updated.isNotBlank() }
                .thenByDescending { it.updated }
                .then(name)
        )

        CreatorSort.UPDATED_OLDEST -> creators.sortedWith(
            compareByDescending<FavoriteArtist> { it.updated.isNotBlank() }
                .thenBy { it.updated }
                .then(name)
        )

        CreatorSort.FAVORITED_NEWEST -> creators.sortedWith(
            compareByDescending<FavoriteArtist> { it.favedSeq }.then(name)
        )

        CreatorSort.FAVORITED_OLDEST -> creators.sortedWith(
            compareBy<FavoriteArtist> { it.favedSeq }.then(name)
        )
    }
}
