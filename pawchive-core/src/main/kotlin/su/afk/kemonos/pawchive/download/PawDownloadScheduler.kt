package su.afk.kemonos.pawchive.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Что делать с начатой очередью, которую нашло только что обновлённое приложение. */
enum class AfterUpdate {
    /** Её работу оборвало обновление: начать заново сразу. */
    RESTART,

    /** Ждёт сети или повтора после ошибки — или уже снова идёт: WorkManager справится сам. */
    LEAVE,

    /** Кончилась, остановлена пользователем или запись не читается: забыть. */
    FORGET,
}

/**
 * @param wasRunning работа шла, когда процесс убили (отметка на диске осталась).
 * @param runningHere она уже снова идёт в этом процессе.
 * @param unfinished у WorkManager она не закончена.
 */
fun afterUpdate(
    readable: Boolean,
    runIsCurrent: Boolean,
    unfinished: Boolean,
    wasRunning: Boolean,
    runningHere: Boolean,
): AfterUpdate = when {
    !readable || !runIsCurrent || !unfinished -> AfterUpdate.FORGET
    !wasRunning || runningHere -> AfterUpdate.LEAVE
    else -> AfterUpdate.RESTART
}

/**
 * Ставит обход ленты в WorkManager.
 *
 * Повтор того же запроса не создаёт вторую работу: файлы, которые уже отданы
 * системному загрузчику, при перезапуске пропускаются, а недокачанное он
 * продолжает сам.
 */
@Singleton
class PawDownloadScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val gate: PawDownloadGate,
    private val ledger: PawFileLedger,
) {

    /**
     * Начатые и не закончившиеся очереди: запрос каждой и отметка «идёт» на
     * время работы воркера. Отметку снимает сам воркер, поэтому после убитого
     * процесса она остаётся — по ней [restartInterrupted] и узнаёт оборванные.
     */
    private val started = context.getSharedPreferences(STARTED_PREFS, Context.MODE_PRIVATE)

    /** Воркеры, которые идут в этом процессе: id работы → имя очереди. */
    private val live = ConcurrentHashMap<UUID, String>()

    fun enqueue(request: PawDownloadRequest) {
        if (request.kinds.isEmpty()) return
        gate.clearSkipped()

        val current = request.copy(runToken = gate.current())
        WorkManager.getInstance(context).enqueueUniqueWork(
            current.uniqueName(),
            ExistingWorkPolicy.KEEP,
            workFor(current),
        )
        started.edit().putString(KEY_REQUEST + current.uniqueName(), current.encode()).apply()
    }

    private fun workFor(request: PawDownloadRequest): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<PawDownloadWorker>()
            .setInputData(request.toWorkData())
            .addTag(WORK_TAG)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

    fun cancelAll() {
        gate.cancel()
        ledger.releaseClaims()
        started.edit().clear().commit()
        WorkManager.getInstance(context).cancelAllWorkByTag(WORK_TAG)
    }

    /** Воркер очереди начал работу. Отметка пишется сразу: процесс могут убить в любой миг. */
    fun markRunning(workId: UUID, uniqueName: String) {
        live[workId] = uniqueName
        started.edit().putBoolean(KEY_RUNNING + uniqueName, true).commit()
    }

    /** Воркер вышел — закончив, до повтора или отменённый. */
    fun markNotRunning(workId: UUID, uniqueName: String) {
        live.remove(workId)
        if (uniqueName !in live.values) started.edit().remove(KEY_RUNNING + uniqueName).apply()
    }

    /** Очередь кончилась насовсем: перезапускать после обновления нечего. */
    /** Идёт ли воркер очереди в этом процессе прямо сейчас: его переносчик забирает и чужие готовые файлы. */
    fun isRunningHere(): Boolean = live.isNotEmpty()

    fun ended(uniqueName: String) {
        started.edit().remove(KEY_REQUEST + uniqueName).remove(KEY_RUNNING + uniqueName).apply()
    }

    /**
     * После обновления приложения: очереди, чью работу оборвало обновление,
     * начинаются заново сразу — новой работой.
     *
     * WorkManager поднял бы их и сам, но убитый запуск он считает неудачной
     * попыткой и сперва выжидает паузу до повтора — от времени, когда очередь
     * поставили. Очередь, начатая за полминуты до обновления, ждала полминуты,
     * и система к тому времени уже не давала показать уведомление загрузки:
     * без него очередь останавливают через десять минут, и каждый новый
     * запуск листает ленту автора с начала.
     *
     * Ждущие сети или повтора после ошибки остаются как есть: их пауза — не
     * случайность.
     *
     * @return сколько очередей начато заново.
     */
    suspend fun restartInterrupted(): Int {
        val manager = WorkManager.getInstance(context)
        val records = started.all
        var restarted = 0
        records.keys.filter { it.startsWith(KEY_REQUEST) }.forEach { key ->
            val name = key.removePrefix(KEY_REQUEST)
            val request = (records[key] as? String)?.let(PawDownloadRequest::decode)
            val decision = afterUpdate(
                readable = request != null,
                runIsCurrent = request != null && gate.isCurrent(request.runToken),
                unfinished = manager.getWorkInfosForUniqueWorkFlow(name).first().any { !it.state.isFinished },
                wasRunning = records[KEY_RUNNING + name] == true,
                runningHere = name in live.values,
            )
            when (decision) {
                AfterUpdate.FORGET -> ended(name)
                AfterUpdate.LEAVE -> Unit
                AfterUpdate.RESTART -> {
                    manager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, workFor(request!!))
                    restarted++
                }
            }
        }
        return restarted
    }

    /**
     * Сколько очередей ещё не закончилось — ждут сети, идут или стоят до
     * повтора, — кроме [except]. Работа, оставшаяся «идущей» от убитого
     * процесса, тоже в счёте: WorkManager поднимет её снова.
     */
    suspend fun unfinishedScans(except: UUID? = null): Int =
        WorkManager.getInstance(context)
            .getWorkInfosByTagFlow(WORK_TAG)
            .first()
            .count { !it.state.isFinished && it.id != except }

    companion object {
        const val WORK_TAG = "pawchive-download"
        private const val STARTED_PREFS = "paw_download_queues"
        private const val KEY_REQUEST = "request:"
        private const val KEY_RUNNING = "running:"
    }
}
