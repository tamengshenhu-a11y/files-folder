package su.afk.kemonos.download.receiver

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.download.domain.usecase.DownloadFeeder
import su.afk.kemonos.download.api.IDownloadCompletionListener
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.storage.api.repository.download.IDeadSourceFilesRepository
import su.afk.kemonos.utils.DispatcherProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Слушает, чем кончилась каждая системная загрузка.
 *
 * Системный загрузчик никому не отчитывается: он просто перестаёт качать. Пока
 * никто его не слушал, семь десятков ответов «404» подряд не оставляли следа
 * нигде — ни в приложении, ни в логе, — и автор заканчивался пустой папкой без
 * единого слова о том, почему.
 *
 * Здесь записывается только окончательное: «файла нет». Обрыв связи или
 * нехватку места списывать нельзя — завтра они пройдут сами.
 */
@AndroidEntryPoint
internal class DownloadCompletionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var handler: DownloadCompletionHandler

    @Inject
    lateinit var dispatchers: DispatcherProvider

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return

        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0L) return

        /**
         * Работа уходит за пределы onReceive, поэтому процесс надо придержать:
         * без этого система вольна убить его прямо посреди записи.
         */
        val pending = goAsync()

        CoroutineScope(SupervisorJob() + dispatchers.io).launch {
            try {
                handler.handle(id)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Что делать, когда загрузка кончилась, — у системного загрузчика
 * ([DownloadCompletionReceiver]) и у своего
 * ([su.afk.kemonos.download.inapp.InAppDownloader]) одинаково.
 */
@Singleton
internal class DownloadCompletionHandler @Inject constructor(
    private val downloads: DownloadManagerDataSource,
    private val deadFiles: IDeadSourceFilesRepository,
    /** Кому ещё надо знать о законченной загрузке: перенос, распаковка. */
    private val listeners: Set<@JvmSuppressWildcards IDownloadCompletionListener>,
    /** Место у загрузчика освободилось: следующая ждущая запись уходит ему сейчас. */
    private val feeder: DownloadFeeder,
) {

    suspend fun handle(id: Long) {
        runCatching { record(id) }
        listeners.forEach { listener ->
            runCatching { listener.onDownloadFinished(id) }
                .onFailure { android.util.Log.w("KemonosBulk", "completion listener failed", it) }
        }
        /**
         * Под тем же goAsync: процесс держат, пока раздатчик ставит. Не
         * дольше бюджета — если сервер попросил паузу, остальное
         * отдаст следующая законченная загрузка.
         */
        withTimeoutOrNull(FEED_BUDGET_MS) { runCatching { feeder.feed() } }
    }

    private suspend fun record(id: Long) {
        val snapshot = runCatching { downloads.querySnapshots(listOf(id))[id] }.getOrNull() ?: return
        if (snapshot.status != DownloadManager.STATUS_FAILED) return

        android.util.Log.i(
            "KemonosBulk",
            "download failed: reason=${snapshot.reason} '${snapshot.title.orEmpty()}'",
        )

        /**
         * Коды ответа источника загрузчик кладёт в ту же графу, что и свои
         * причины отказа, но без пересечений: свои у него меньше тысячи.
         */
        if (snapshot.reason !in GONE_CODES) return

        val url = snapshot.remoteUri?.takeIf { it.isNotBlank() } ?: return

        deadFiles.markDead(url = url, httpCode = snapshot.reason)

        android.util.Log.i(
            "KemonosBulk",
            "source has no file (${snapshot.reason}): '${snapshot.title.orEmpty()}'",
        )
    }

    private companion object {
        /** Нет и не будет: удалён или спрятан навсегда. */
        val GONE_CODES = setOf(404, 410)

        /** Сколько держать процесс ради раздачи ждущих: несколько постановок с паузой в секунду между ними. */
        const val FEED_BUDGET_MS = 8_000L
    }
}
