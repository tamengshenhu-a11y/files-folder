package su.afk.kemonos.pikpak.data.oss

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import su.afk.kemonos.pikpak.di.PikPakUploadOkHttp
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import su.afk.kemonos.utils.DispatcherProvider
import kotlinx.coroutines.withContext

internal class OssUploadException(message: String) : IOException(message)

/**
 * Кладёт файл в бакет OSS одним PUT.
 *
 * Multipart сознательно не используется: вложения постов — картинки и видео,
 * а простой PUT покрывает объекты до 5 ГБ. Ограничение отражено в [MAX_SIZE_BYTES].
 */
internal class AliyunOssUploader @Inject constructor(
    @param:PikPakUploadOkHttp private val client: OkHttpClient,
    private val dispatchers: DispatcherProvider,
) {

    suspend fun put(
        credentials: OssCredentials,
        contentLength: Long,
        mimeType: String?,
        openStream: () -> InputStream,
        onProgress: (bytesSent: Long) -> Unit,
    ): Unit = withContext(dispatchers.io) {
        if (contentLength > MAX_SIZE_BYTES) {
            throw OssUploadException(
                "File is too large for a single PUT: $contentLength bytes"
            )
        }

        val contentType = mimeType?.takeIf { it.isNotBlank() } ?: DEFAULT_CONTENT_TYPE
        val date = OssSignature.httpDate()
        val ossHeaders = mapOf("x-oss-security-token" to credentials.securityToken)

        val authorization = OssSignature.authorization(
            credentials = credentials,
            method = "PUT",
            contentMd5 = "",
            contentType = contentType,
            date = date,
            ossHeaders = ossHeaders,
            /** В подпись идёт неэкранированный ключ, в URL — экранированный. */
            resource = "/${credentials.bucket}/${credentials.key}",
        )

        val url = HttpUrl.Builder()
            .scheme("https")
            .host(credentials.bucketHost())
            .apply { credentials.key.split('/').forEach(::addPathSegment) }
            .build()

        val request = Request.Builder()
            .url(url)
            .put(
                ProgressRequestBody(
                    contentType = contentType.toMediaTypeOrNull(),
                    contentLength = contentLength,
                    openStream = openStream,
                    onProgress = onProgress,
                )
            )
            .header("Date", date)
            .header("Authorization", authorization)
            .header("x-oss-security-token", credentials.securityToken)
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw OssUploadException(
                    "OSS upload failed: HTTP ${response.code} ${response.message}"
                )
            }
        }
    }

    private companion object {
        const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
        const val MAX_SIZE_BYTES = 5L * 1024 * 1024 * 1024
    }
}
