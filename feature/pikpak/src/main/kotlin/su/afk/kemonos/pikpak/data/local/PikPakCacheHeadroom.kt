package su.afk.kemonos.pikpak.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider

/**
 * Предел на черновики в кэше.
 *
 * Подготовка бежит впереди выгрузки: пока файлы поста ждут своей очереди в
 * облако, их байты лежат на устройстве. Без предела они занимают его целиком —
 * однажды кэш дорос до двадцати четырёх гигабайт.
 *
 * Спрашивать его обязаны все, кто кладёт сюда байты. Разбор облачных архивов
 * первое время этого не делал, и получалось однобоко: подготовку предел
 * придерживал, а разбор продолжал качать архивы мимо него.
 */
@Singleton
internal class PikPakCacheHeadroom @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val sweeper: PikPakDraftSweeper,
    private val dispatchers: DispatcherProvider,
) {

    /**
     * Ждёт, пока черновики не перестанут занимать больше положенного.
     *
     * Сперва убирает брошенное, а уже потом ждёт: кэш переполняют не файлы в
     * работе, а папки воркеров, остановленных системой на середине. Убирать их
     * было некому, пока идёт работа, а работа не шла, пока они занимают место —
     * ожидание из этого круга не выводило никогда.
     *
     * Ждёт заметно меньше, чем система даёт воркеру на всё про всё: прежние
     * полчаса не помещались в окно выполнения, и воркера убивали прямо в
     * ожидании.
     *
     * @return false — места так и не появилось.
     */
    suspend fun await(): Boolean {
        repeat(WAIT_ATTEMPTS) { attempt ->
            val used = withContext(dispatchers.io) { PikPakCachePaths.drafts(context).sizeBytes() }
            if (used < LIMIT_BYTES) return true

            if (attempt == 0) {
                val freed = runCatching { sweeper.sweepStale() }.getOrDefault(0L)
                if (freed > 0L) return@repeat
            }

            android.util.Log.i(
                "KemonosBulk",
                "drafts at ${used / MB} MB, waiting for uploads to catch up",
            )
            delay(WAIT_MS)
        }

        return withContext(dispatchers.io) { PikPakCachePaths.drafts(context).sizeBytes() } < LIMIT_BYTES
    }

    private companion object {
        /**
         * Предел черновиков.
         *
         * Считается редко: обход дерева на десятки гигабайт стоит дорого, а
         * очередь выгрузки за секунду заметно не меняется.
         */
        const val LIMIT_BYTES = 20L * 1024 * 1024 * 1024
        const val WAIT_MS = 30_000L
        const val WAIT_ATTEMPTS = 8
        const val MB = 1024 * 1024
    }
}
