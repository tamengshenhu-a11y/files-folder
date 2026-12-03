package su.afk.kemonos.download.inapp

import android.app.DownloadManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import su.afk.kemonos.download.api.ResolvedSource
import su.afk.kemonos.download.api.SourceFailure
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Можно ли сейчас качать: сеть есть и, если просили только Wi‑Fi, она безлимитная. */
internal enum class NetworkState { READY, NONE, METERED }

/** Что сейчас с загрузкой — для строки в списке и счёта мест. */
internal data class TransferState(
    val status: Int,
    val reason: Int = 0,
    val doneBytes: Long = 0L,
    val totalBytes: Long = -1L,
)

internal sealed interface TransferOutcome {
    data class Done(val file: File, val bytes: Long) : TransferOutcome

    /** @param reason код ответа сервера или ERROR_* загрузчика — как у системного. */
    data class Failed(val reason: Int) : TransferOutcome
}

/**
 * Скачивает один файл сам, без системного загрузчика.
 *
 * Системный загрузчик на Android 16 живёт по квоте заданий приложения: двадцать
 * минут работы в час, семьдесят пять файлов в час, и уведомление загрузки
 * этого не снимает. На S26 очередь вставала намертво, стоило свернуть
 * приложение («ждём места пять минут: качается 0, придержано 1»), и
 * трогалась, только когда его открывали. Этот путь работает внутри воркера
 * очереди, у которого есть уведомление (служба переднего плана), — квота
 * заданий его не касается.
 *
 * Просьбы держателя серверов те же, что у системного пути: запросы — не чаще
 * [waitTurn] (повторы тоже), попросил подождать (429, 503) — ждём сколько
 * сказал, подписываемся своим User-Agent. Обрыв — продолжаем с того же байта.
 *
 * @param waitTurn очередь к серверу ([su.afk.kemonos.utils.net.SourceRequestPacer]).
 * @param network можно ли качать прямо сейчас.
 * @param resolve запрос за ссылкой перед каждой попыткой
 * ([su.afk.kemonos.download.api.IDownloadSourceResolver]): у ссылок вида
 * `gdrive://` он свой, со свежим токеном. Обычная ссылка качается как есть.
 */
internal class InAppTransfer(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val waitTurn: suspend () -> Unit,
    private val network: suspend (wifiOnly: Boolean) -> NetworkState,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
    private val resolve: suspend (url: String, retry: Boolean) -> ResolvedSource = { url, _ ->
        ResolvedSource.Http(url, rejectHtml = false)
    },
    /** The server of [url] answered "busy" and asked to wait this long (null: it did not say). */
    private val onBusy: (url: String, retryAfterMs: Long?) -> Unit = { _, _ -> },
) {

    /**
     * @param turnTaken очередь к серверу для первого запроса уже выстояна —
     * так ставит очередь загрузок ([su.afk.kemonos.download.util.DownloadUtil.awaitDownloadSlot]).
     * @param report новое состояние: статус, причина, байты.
     */
    suspend fun run(
        url: String,
        destination: File,
        wifiOnly: Boolean,
        turnTaken: Boolean,
        report: (TransferState) -> Unit,
    ): TransferOutcome {
        val part = File(destination.path + PART_SUFFIX)
        destination.parentFile?.mkdirs()
        var ownTurn = !turnTaken
        var serverRetries = 0
        var brokenTries = 0
        var total = -1L
        /** Токен уже обновляли после 401: второй 401 — отказ, а не повод крутиться. */
        var tokenRenewed = false
        var renewToken = false

        while (true) {
            awaitNetwork(wifiOnly, part, total, report)
            if (ownTurn) waitTurn()
            ownTurn = true

            val have = if (part.isFile) part.length() else 0L
            report(TransferState(DownloadManager.STATUS_RUNNING, doneBytes = have, totalBytes = total))

            val source = when (val resolved = resolve(url, renewToken)) {
                is ResolvedSource.Refused -> return TransferOutcome.Failed(resolved.reason)
                is ResolvedSource.Http -> resolved
            }
            renewToken = false

            val step = try {
                fetch(source, part, have, total, report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                /** Кончилось место — повторы не помогут: как у системного, сразу. */
                if (isNoSpace(error)) return TransferOutcome.Failed(DownloadManager.ERROR_INSUFFICIENT_SPACE)
                Step.Broken
            }

            when (step) {
                is Step.Complete -> return finish(part, destination, step.total)
                is Step.Restart -> {
                    part.delete()
                    total = -1L
                    brokenTries++
                    if (brokenTries > MAX_BROKEN) return TransferOutcome.Failed(DownloadManager.ERROR_CANNOT_RESUME)
                }
                is Step.Busy -> {
                    onBusy(url, step.retryAfterMs)
                    serverRetries++
                    if (serverRetries > MAX_SERVER_RETRIES) return TransferOutcome.Failed(step.code)
                    /**
                     * The server's Retry-After is the least we wait, and each new
                     * "busy" waits longer: Pawchive answered "10 s" five times in a
                     * row on the S25 (2026-12-01) and the file failed, a retry every
                     * 10 s keeping its limit going; a minute later it came at once.
                     */
                    val escalating = BUSY_MIN_MS shl (serverRetries - 1)
                    val wait = maxOf(step.retryAfterMs ?: (BUSY_BASE_MS shl (serverRetries - 1)), escalating)
                        .coerceIn(BUSY_MIN_MS, BUSY_MAX_MS)
                    /** Как у системного: «ждёт повтора» — очередь загрузок по нему сбавляет ход. */
                    report(TransferState(DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_TO_RETRY, partLength(part), total))
                    sleep(wait)
                }
                is Step.Refused -> return TransferOutcome.Failed(step.code)
                is Step.TokenExpired -> {
                    if (tokenRenewed) return TransferOutcome.Failed(HTTP_UNAUTHORIZED)
                    tokenRenewed = true
                    renewToken = true
                }
                is Step.Short, Step.Broken -> {
                    if (step is Step.Short) total = step.total
                    brokenTries++
                    if (brokenTries > MAX_BROKEN) return TransferOutcome.Failed(DownloadManager.ERROR_HTTP_DATA_ERROR)
                    report(TransferState(DownloadManager.STATUS_PAUSED, DownloadManager.PAUSED_WAITING_FOR_NETWORK, partLength(part), total))
                    sleep((BROKEN_BASE_MS shl (brokenTries - 1)).coerceAtMost(BROKEN_MAX_MS))
                }
            }
        }
    }

    private suspend fun awaitNetwork(wifiOnly: Boolean, part: File, total: Long, report: (TransferState) -> Unit) {
        while (true) {
            val reason = when (network(wifiOnly)) {
                NetworkState.READY -> return
                NetworkState.NONE -> DownloadManager.PAUSED_WAITING_FOR_NETWORK
                NetworkState.METERED -> DownloadManager.PAUSED_QUEUED_FOR_WIFI
            }
            report(TransferState(DownloadManager.STATUS_PAUSED, reason, partLength(part), total))
            sleep(NETWORK_POLL_MS)
        }
    }

    /** Один запрос: с начала или с [have]-го байта. */
    private suspend fun fetch(
        source: ResolvedSource.Http,
        part: File,
        have: Long,
        knownTotal: Long,
        report: (TransferState) -> Unit,
    ): Step {
        val request = Request.Builder()
            .url(source.url)
            .header("User-Agent", userAgent)
            /** Без сжатия: иначе длина и докачка с середины считаются по сжатому. */
            .header("Accept-Encoding", "identity")
            .apply { source.headers.forEach { (name, value) -> header(name, value) } }
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        val call = client.newCall(request)
        /**
         * Stopped: the socket is closed at once. A plain completion handler
         * only runs once the job has finished — and the job cannot finish
         * while its thread sits in a blocking read — so a stalled connection
         * held "stop all" for the whole read timeout (60 s), one download
         * after another.
         */
        @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
        val cancelOnStop = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { call.cancel() }
        try {
            call.execute().use { response ->
                val code = response.code
                /** Перенаправили на страницу входа: файл открывается только своей учётной записью. */
                if (response.request.url.host in source.signInHosts) return Step.Refused(SourceFailure.NEEDS_ACCOUNT)
                if (code == HTTP_UNAUTHORIZED && source.headers.keys.any { it.equals("Authorization", ignoreCase = true) }) {
                    return Step.TokenExpired
                }
                /**
                 * Веб-страница вместо файла (вход, «лимит исчерпан»): под именем
                 * файла её не сохраняем. Настоящий HTML-файл приходит вложением
                 * (`Content-Disposition: attachment`) — его качаем.
                 */
                if (source.rejectHtml && (code == 200 || code == 206) && response.isHtml() && !response.isAttachment()) {
                    val page = if (source.limitMarkers.isEmpty()) "" else response.peekBody(PAGE_PEEK_BYTES).string().lowercase()
                    val limited = source.limitMarkers.any { it in page }
                    return Step.Refused(if (limited) SourceFailure.LIMITED else SourceFailure.NOT_A_FILE)
                }
                val append = when {
                    code == 206 && have > 0 -> {
                        val range = parseContentRange(response.header("Content-Range"))
                        if (range == null || range.first != have) return Step.Restart
                        true
                    }
                    code == 200 || code == 206 -> false
                    code == 416 && have > 0 -> {
                        /** Докачано целиком ещё в прошлый раз: дальше просить нечего. */
                        val whole = parseContentRange(response.header("Content-Range"))?.third ?: knownTotal
                        return if (whole == have) Step.Complete(have) else Step.Restart
                    }
                    code in BUSY_CODES -> return Step.Busy(code, retryAfterMs(response.header("Retry-After")))
                    else -> return Step.Refused(code)
                }
                val body = response.body
                val length = body.contentLength()
                val total = when {
                    append -> parseContentRange(response.header("Content-Range"))?.third?.takeIf { it >= 0 }
                        ?: if (length >= 0) have + length else -1L
                    else -> length
                }
                var done = if (append) have else 0L
                report(TransferState(DownloadManager.STATUS_RUNNING, doneBytes = done, totalBytes = total))
                var reportedAt = now()
                FileOutputStream(part, append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            done += read
                            val t = now()
                            if (t - reportedAt >= REPORT_EVERY_MS) {
                                reportedAt = t
                                report(TransferState(DownloadManager.STATUS_RUNNING, doneBytes = done, totalBytes = total))
                            }
                        }
                    }
                    out.fd.sync()
                }
                /** Сервер закрыл раньше обещанного: докачаем остаток следующим запросом. */
                if (total >= 0 && done < total) return Step.Short(total)
                return Step.Complete(done)
            }
        } finally {
            cancelOnStop?.dispose()
        }
    }

    /** Недокачанное — на место, под своим именем; занято — с «-1», «-2», как у системного загрузчика. */
    private fun finish(part: File, destination: File, bytes: Long): TransferOutcome {
        var target = destination
        var n = 1
        while (target.exists()) {
            if (target.isFile && target.length() == bytes && bytes > 0) {
                part.delete()
                return TransferOutcome.Done(target, bytes)
            }
            target = File(destination.parentFile, "${destination.nameWithoutExtension}-$n${destination.extension.let { if (it.isEmpty()) "" else ".$it" }}")
            n++
        }
        if (!part.renameTo(target)) return TransferOutcome.Failed(DownloadManager.ERROR_FILE_ERROR)
        return TransferOutcome.Done(target, bytes)
    }

    private fun partLength(part: File): Long = if (part.isFile) part.length() else 0L

    private fun okhttp3.Response.isHtml(): Boolean =
        header("Content-Type")?.substringBefore(';')?.trim()?.equals("text/html", ignoreCase = true) == true

    private fun okhttp3.Response.isAttachment(): Boolean =
        header("Content-Disposition")?.trim()?.startsWith("attachment", ignoreCase = true) == true

    private fun isNoSpace(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { e ->
            val text = e.message.orEmpty()
            "ENOSPC" in text || "No space left" in text
        }

    private sealed interface Step {
        data class Complete(val total: Long) : Step
        /** Сервер закрыл раньше обещанного: остаток — следующим запросом, с этого места. */
        data class Short(val total: Long) : Step
        data object Restart : Step
        data class Busy(val code: Int, val retryAfterMs: Long?) : Step
        data class Refused(val code: Int) : Step
        data object Broken : Step
        /** 401 на запрос с токеном: токен истёк, нужен новый ([resolve] с retry). */
        data object TokenExpired : Step
    }

    internal companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val PAGE_PEEK_BYTES = 64L * 1024

        /** Сервер занят или просит подождать: повторить позже, а не бросить. */
        val BUSY_CODES = setOf(429, 500, 502, 503, 504)
        const val MAX_SERVER_RETRIES = 5
        const val BUSY_BASE_MS = 30_000L
        const val BUSY_MIN_MS = 10_000L
        const val BUSY_MAX_MS = 300_000L

        /** Обрывы связи: 3 с, 6, 12 … до минуты, не больше [MAX_BROKEN] раз подряд. */
        const val MAX_BROKEN = 8
        const val BROKEN_BASE_MS = 3_000L
        const val BROKEN_MAX_MS = 60_000L

        const val NETWORK_POLL_MS = 5_000L
        const val BUFFER_BYTES = 64 * 1024
        const val REPORT_EVERY_MS = 250L

        /** «bytes 100-199/1000» → (100, 199, 1000); «bytes *&#47;1000» → (-1, -1, 1000); всего неизвестно — -1. */
        fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
            val value = header?.trim()?.removePrefix("bytes")?.trim() ?: return null
            val (span, size) = value.split('/', limit = 2).takeIf { it.size == 2 } ?: return null
            val total = size.trim().toLongOrNull() ?: -1L
            if (span.trim() == "*") return Triple(-1L, -1L, total)
            val (start, end) = span.split('-', limit = 2).takeIf { it.size == 2 } ?: return null
            return Triple(start.trim().toLongOrNull() ?: return null, end.trim().toLongOrNull() ?: return null, total)
        }

        /** Retry-After: секунды или дата HTTP. */
        fun retryAfterMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
            val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            value.toLongOrNull()?.let { return it * 1000L }
            return runCatching {
                java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli() - nowMs
            }.getOrNull()?.coerceAtLeast(0L)
        }
    }
}
