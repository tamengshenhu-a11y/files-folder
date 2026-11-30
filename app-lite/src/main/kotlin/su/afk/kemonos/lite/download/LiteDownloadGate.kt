package su.afk.kemonos.lite.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import su.afk.kemonos.download.api.IDownloadQueueControl
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Засов на загрузки.
 *
 * «Остановить» обязано значить «ни одного байта больше»: не «перестать ставить
 * новые», не «остановить то, что успели». Поэтому засов — не флаг в памяти
 * экрана, а запертое состояние, которое переживает и уход с экрана, и смерть
 * процесса. Снять его может только явное действие: следующий запуск загрузки.
 *
 * Порядок внутри [stop] важен: сперва запираем, и только потом снимаем то, что
 * уже раздали системе. Наоборот — и цикл, работающий в этот момент, успел бы
 * подложить новое задание сразу после остановки.
 */
@Singleton
class LiteDownloadGate @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val queueControl: IDownloadQueueControl,
) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _stopped = MutableStateFlow(prefs.getBoolean(KEY_STOPPED, false))
    val stopped: StateFlow<Boolean> = _stopped.asStateFlow()

    /** Спрашивается перед каждым заданием, а не один раз на запуск. */
    fun isStopped(): Boolean = _stopped.value

    suspend fun stop() {
        latch(true)

        /** Уже отданное системе снимаем следом: вернуть его можно будет вручную. */
        runCatching { queueControl.stopAll() }
    }

    /**
     * Снимает засов.
     *
     * Вызывается только оттуда, где пользователь сам начал загрузку: иначе
     * «остановлено» перестало бы что-либо значить.
     */
    fun allowStart() = latch(false)

    private fun latch(value: Boolean) {
        prefs.edit().putBoolean(KEY_STOPPED, value).commit()
        _stopped.value = value
    }

    private companion object {
        const val PREFS = "lite_downloads"
        const val KEY_STOPPED = "stopped"
    }
}
