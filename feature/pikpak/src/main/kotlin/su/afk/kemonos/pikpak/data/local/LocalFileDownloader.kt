package su.afk.kemonos.pikpak.data.local

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import okhttp3.Request
import su.afk.kemonos.pikpak.di.PikPakUploadOkHttp
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.net.SourcePolitePolicy
import su.afk.kemonos.utils.net.SourceRequestPacer
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.withContext

/**
 * @param httpCode ответ источника; null — до ответа дело не дошло (сеть, таймаут).
 */
internal class LocalDownloadException(
    message: String,
    val httpCode: Int? = null,
) : IOException(message) {

    /**
     * Источник ответил, что файла нет и не будет.
     *
     * Повторять такое бессмысленно: WorkManager ждёт между попытками всё
     * дольше, и пост, которого попросту не существует, держит полосу
     * прогресса у самого конца минутами.
     */
    val isPermanent: Boolean
        get() = httpCode in PERMANENT_CODES

    private companion object {
        val PERMANENT_CODES = setOf(400, 401, 403, 404, 410, 451)
    }
}

/**
 * Скачивает файл источника на устройство — первая половина конвейера.
 *
 * Системный DownloadManager здесь не подходит: он не даёт дождаться конкретной
 * загрузки внутри воркера и не сообщает, куда именно положил файл, а вторую
 * стадию (отдачу в PikPak) без пути к файлу не начать.
 */
internal class LocalFileDownloader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:PikPakUploadOkHttp private val client: OkHttpClient,
    private val dispatchers: DispatcherProvider,
) {

    /**
     * @param subDir путь внутри «Загрузок» — используется, только когда
     *        [keepInDownloads] = true.
     */
    suspend fun download(
        url: String,
        fileName: String,
        subDir: String,
        keepInDownloads: Boolean,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
    ): LocalFile = withContext(dispatchers.io) {
        /** Держатель файловых серверов просил не чаще одного запроса в секунду. */
        SourceRequestPacer.awaitTurn()

        val request = Request.Builder()
            .url(url)
            /** Представляемся: за браузер себя не выдаём, писать есть куда. */
            .header("User-Agent", SourcePolitePolicy.userAgent(SourcePolitePolicy.APP_VERSION, SourcePolitePolicy.CONTACT))
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw LocalDownloadException(
                    message = "Download failed: HTTP ${response.code} $url",
                    httpCode = response.code,
                )
            }
            val body = response.body
            val totalBytes = body.contentLength()
            val mimeType = response.header("Content-Type")?.substringBefore(';')?.trim()
                ?: guessMimeType(fileName)

            if (keepInDownloads) {
                writeToDownloads(
                    fileName = fileName,
                    subDir = subDir,
                    mimeType = mimeType,
                    totalBytes = totalBytes,
                    source = body.byteStream(),
                    onProgress = onProgress,
                )
            } else {
                writeToCache(
                    fileName = fileName,
                    subDir = subDir,
                    mimeType = mimeType,
                    totalBytes = totalBytes,
                    source = body.byteStream(),
                    onProgress = onProgress,
                )
            }
        }
    }

    /**
     * Кладёт готовый файл из кэша в общие «Загрузки».
     *
     * Нужно распакованным архивам: их содержимое появляется на диске уже
     * после скачивания, а имя и папка известны только после нумерации.
     */
    suspend fun publishToDownloads(
        source: File,
        fileName: String,
        subDir: String,
    ): LocalFile = withContext(dispatchers.io) {
        source.inputStream().use { stream ->
            writeToDownloads(
                fileName = fileName,
                subDir = subDir,
                mimeType = guessMimeType(fileName),
                totalBytes = source.length(),
                source = stream,
                onProgress = { _, _ -> },
            )
        }
    }

    /**
     * MediaStore, а не прямая запись в Downloads: начиная с Android 10 общий
     * каталог недоступен напрямую, а разрешения на внешнее хранилище
     * приложение не запрашивает.
     */
    private fun writeToDownloads(
        fileName: String,
        subDir: String,
        mimeType: String?,
        totalBytes: Long,
        source: java.io.InputStream,
        onProgress: (Long, Long) -> Unit,
    ): LocalFile {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            mimeType?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/$subDir".trimEnd('/'),
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection, values)
            ?: throw LocalDownloadException("MediaStore rejected the insert")

        val written = try {
            val stream = resolver.openOutputStream(uri)
                ?: throw LocalDownloadException("Cannot open output stream")
            stream.use { output -> copy(source, output, totalBytes, onProgress) }
        } catch (t: Throwable) {
            /** Незавершённая запись осталась бы «висящей» в MediaStore. */
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }

        resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
            null,
            null,
        )

        return LocalFile(
            uri = uri,
            sizeBytes = written,
            mimeType = mimeType,
            displayName = fileName,
            temporary = false,
        )
    }

    private fun writeToCache(
        fileName: String,
        subDir: String,
        mimeType: String?,
        totalBytes: Long,
        source: java.io.InputStream,
        onProgress: (Long, Long) -> Unit,
    ): LocalFile {
        val dir = File(context.cacheDir, "$CACHE_DIR/$subDir").apply { mkdirs() }
        val target = File(dir, fileName)

        val written = try {
            target.outputStream().use { output -> copy(source, output, totalBytes, onProgress) }
        } catch (t: Throwable) {
            target.delete()
            throw t
        }

        return LocalFile(
            uri = target.toUri(),
            sizeBytes = written,
            mimeType = mimeType,
            displayName = fileName,
            temporary = true,
        )
    }

    private fun copy(
        source: java.io.InputStream,
        target: java.io.OutputStream,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var read = 0L
        var lastReported = 0L

        while (true) {
            val count = source.read(buffer)
            if (count == -1) break

            target.write(buffer, 0, count)
            read += count

            if (read - lastReported >= PROGRESS_STEP_BYTES) {
                lastReported = read
                onProgress(read, totalBytes)
            }
        }
        target.flush()
        onProgress(read, if (totalBytes > 0) totalBytes else read)
        return read
    }

    /** Удаляет только временную копию: файл из «Загрузок» принадлежит пользователю. */
    suspend fun deleteIfTemporary(file: LocalFile) = withContext(dispatchers.io) {
        if (!file.temporary) return@withContext
        runCatching { file.uri.path?.let { File(it).delete() } }
        Unit
    }

    fun openStream(uri: Uri): java.io.InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw LocalDownloadException("Cannot open $uri")

    private fun guessMimeType(fileName: String): String? {
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
        if (extension.isBlank()) return null
        return MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extension.lowercase())
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val PROGRESS_STEP_BYTES = 512 * 1024L
        const val CACHE_DIR = "pikpak"
    }
}
