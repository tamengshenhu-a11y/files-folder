package su.afk.kemonos.pawchive

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Экраны, которых нет в основном приложении: они существуют только здесь. */
sealed interface PawDestination : NavKey {

    /** Список избранных авторов. Корень вкладки. */
    @Serializable
    data object Creators : PawDestination

    /** Посты одного автора, страницами. */
    @Serializable
    data class Posts(
        val service: String,
        val creatorId: String,
        val creatorName: String,
    ) : PawDestination

    /** Вход и адрес источника. */
    @Serializable
    data object Account : PawDestination

    /** Настройки этой сборки: загрузки, миниатюры, кэш. */
    @Serializable
    data object Settings : PawDestination

    /**
     * Заглушка для переходов, которых в этой сборке нет.
     *
     * Экран поста умеет вести в чат и в настройки; обеих фич здесь нет.
     */
    @Serializable
    data object Unavailable : PawDestination
}
