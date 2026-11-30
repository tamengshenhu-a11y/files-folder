package su.afk.kemonos.utils.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Общая на всё приложение задержка между запросами к файлам.
 *
 * Один на процесс: ограничение считается по серверу источника, а не по воркеру,
 * и десяток воркеров, каждый со своим счётчиком, вместе выдавали бы десяток
 * запросов в секунду.
 *
 * Лежит в общем модуле, а не в фиче переноса, потому что просьба держателя
 * серверов относится к приложению целиком. Пока пейсер был внутри PikPak,
 * второй путь загрузки — через системный загрузчик — шёл мимо него вовсе.
 *
 * Объект, а не внедряемая зависимость: счёт идёт по одному серверу на весь
 * процесс, и второго экземпляра быть не должно ни при каких настройках графа.
 */
object SourceRequestPacer {

    private val lock = Mutex()
    private var lastRequestAtMs = 0L

    /** Ждёт, пока с прошлого запроса пройдёт положенный промежуток. */
    suspend fun awaitTurn() {
        val waitMs = lock.withLock {
            val now = System.currentTimeMillis()
            val earliest = lastRequestAtMs + SourcePolitePolicy.MIN_REQUEST_INTERVAL_MS

            /** Место в очереди занимается сразу: иначе ждущие стартуют разом. */
            lastRequestAtMs = maxOf(now, earliest)
            (earliest - now).coerceAtLeast(0L)
        }

        if (waitMs > 0) delay(waitMs)
    }
}
