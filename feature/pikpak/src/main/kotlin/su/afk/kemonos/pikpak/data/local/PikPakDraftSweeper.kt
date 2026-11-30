package su.afk.kemonos.pikpak.data.local

import android.content.Context
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import su.afk.kemonos.storage.api.repository.pikpak.IPikPakTransfersRepository
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider
import kotlinx.coroutines.withContext

/**
 * Уборка брошенных черновиков.
 *
 * Воркер подготовки, остановленный системой на середине, оставляет скачанное
 * в своей папке, и убрать его больше некому. За пару дней работы таких папок
 * набираются сотни, а с ними десятки гигабайт — и подготовка упирается в
 * собственный предел кэша.
 *
 * Поэтому уборка вынесена отдельно от очереди: раньше её звали только при
 * запуске приложения и когда работы не оставалось вовсе, а именно в этом
 * состоянии очередь и застревала — черновики не убрать, пока идёт работа,
 * и работа не идёт, пока не убраны черновики.
 */
@Singleton
internal class PikPakDraftSweeper @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val transfers: IPikPakTransfersRepository,
    private val dispatchers: DispatcherProvider,
) {

    /**
     * Убирает всё, к чему давно никто не притрагивался.
     *
     * Возраст — единственный надёжный признак брошенного: работающий воркер
     * трогает свою папку непрерывно. Файлы заданий по возрасту не убираются
     * вовсе: пост может ждать своей очереди дольше любого разумного срока, а
     * без задания воркер просыпается ни с чем и молча теряет пост.
     *
     * @return сколько байт освободилось.
     */
    suspend fun sweepStale(): Long {
        /**
         * Не знаем, что занято, — не трогаем ничего.
         *
         * Лишний гигабайт в кэше переживается; стёртое содержимое архива,
         * которого больше нет ни у источника, ни в облаке, — нет.
         */
        val spokenFor = spokenFor() ?: return 0L

        return withContext(dispatchers.io) {
            val now = System.currentTimeMillis()
            var freed = 0L

            PikPakCachePaths.drafts(context).listFiles().orEmpty().forEach { entry ->
                if (now - entry.lastModified() < STALE_DRAFT_MS) return@forEach
                if (entry.name in spokenFor) return@forEach

                freed += entry.walkBottomUp().sumOf { if (it.isFile) it.length() else 0L }
                runCatching { entry.deleteRecursively() }
            }

            if (freed > 0L) {
                android.util.Log.i("KemonosBulk", "stale drafts removed, freed=${freed / MB} MB")
            }

            freed
        }
    }

    /**
     * Папки, на которые ещё рассчитывает очередь выгрузки.
     *
     * Возраста для них мало. Содержимое распакованного архива лежит здесь же,
     * а его «источник» — это он сам: адрес переноса указывает на тот же файл,
     * и скачать его заново неоткуда. Сам архив в облаке к этому времени уже
     * убран, у источника файлов давно нет — стёртая папка означала бы, что
     * содержимое пропало насовсем. Обычные черновики поста переживают уборку
     * легче, но и за ними лишний раз ходить к источнику незачем: его держатель
     * просил не частить.
     */
    private suspend fun spokenFor(): Set<String>? {
        val root = PikPakCachePaths.drafts(context).absolutePath

        return runCatching {
            transfers.pending().mapNotNullTo(mutableSetOf()) { transfer ->
                val path = transfer.localUri?.let { runCatching { it.toUri().path }.getOrNull() }
                    ?: return@mapNotNullTo null

                if (!path.startsWith(root)) return@mapNotNullTo null

                path.removePrefix(root)
                    .trimStart('/')
                    .substringBefore('/')
                    .takeIf { it.isNotBlank() }
            }
        }.getOrElse {
            android.util.Log.w("KemonosBulk", "pending lookup failed, sweeping nothing", it)
            null
        }
    }

    private companion object {
        /**
         * Возраст, после которого черновик считается брошенным.
         *
         * С запасом больше самого долгого поста: пара часов на один пост не
         * набирается даже с архивом на гигабайты и медленной сетью.
         */
        const val STALE_DRAFT_MS = 2L * 60 * 60 * 1_000
        const val MB = 1024 * 1024
    }
}
