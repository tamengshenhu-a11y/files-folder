package su.afk.kemonos.lite

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Экраны, которых нет в основном приложении: они существуют только здесь. */
sealed interface LiteDestination : NavKey {

    /** Файлы одного автора, разобранные по виду и готовые к выбору. */
    @Serializable
    data class Candidates(
        val service: String,
        val creatorId: String,
        val creatorName: String,
    ) : LiteDestination

    /** Вход и адрес источника: других настроек у этой сборки нет. */
    @Serializable
    data object Account : LiteDestination

    /**
     * Заглушка для переходов, которых в этой сборке нет.
     *
     * Экран профиля умеет вести в настройки и в облако; обе фичи сюда не
     * входят, и вместо исключения пользователь видит объяснение.
     */
    @Serializable
    data object Unavailable : LiteDestination
}
