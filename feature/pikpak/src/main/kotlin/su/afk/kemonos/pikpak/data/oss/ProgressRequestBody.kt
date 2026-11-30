package su.afk.kemonos.pikpak.data.oss

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.InputStream

/**
 * Тело запроса, читающее файл потоком и сообщающее прогресс.
 *
 * [openStream] вызывается на каждую отправку, а не один раз: OkHttp может
 * повторить запрос (редирект, переоткрытие соединения), и переиспользованный
 * поток отдал бы пустое тело.
 */
internal class ProgressRequestBody(
    private val contentType: MediaType?,
    private val contentLength: Long,
    private val openStream: () -> InputStream,
    private val onProgress: (bytesSent: Long) -> Unit,
) : RequestBody() {

    override fun contentType(): MediaType? = contentType

    override fun contentLength(): Long = contentLength

    override fun writeTo(sink: BufferedSink) {
        var sent = 0L
        var lastReported = 0L

        openStream().use { stream ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break

                sink.write(buffer, 0, read)
                sent += read

                /** Прогресс пишется в БД — не чаще, чем раз в порцию. */
                if (sent - lastReported >= PROGRESS_STEP_BYTES) {
                    lastReported = sent
                    onProgress(sent)
                }
            }
        }

        onProgress(sent)
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val PROGRESS_STEP_BYTES = 512 * 1024L
    }
}
