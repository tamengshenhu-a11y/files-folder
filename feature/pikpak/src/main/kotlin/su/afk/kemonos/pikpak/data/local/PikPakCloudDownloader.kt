package su.afk.kemonos.pikpak.data.local

import okhttp3.OkHttpClient
import okhttp3.Request
import su.afk.kemonos.pikpak.di.PikPakUploadOkHttp
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider
import kotlinx.coroutines.withContext

/**
 * Забирает файл обратно из облака.
 *
 * Отдельно от [LocalFileDownloader] намеренно: тот выдерживает паузу в секунду
 * между запросами, потому что так просил держатель файловых серверов
 * источника. Здесь другой сервер — свой же диск, — и придерживать себя перед
 * ним незачем.
 */
@Singleton
internal class PikPakCloudDownloader @Inject constructor(
    @param:PikPakUploadOkHttp private val client: OkHttpClient,
    private val dispatchers: DispatcherProvider,
) {

    suspend fun download(url: String, fileName: String, workDir: File): File = withContext(dispatchers.io) {
        val target = File(workDir, fileName).apply { parentFile?.mkdirs() }

        val response = client.newCall(Request.Builder().url(url).build()).execute()

        response.use {
            if (!it.isSuccessful) {
                throw IOException("Cloud download failed: HTTP ${it.code} $fileName")
            }

            val body = it.body ?: throw IOException("Cloud download returned nothing: $fileName")

            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }

        target
    }
}
