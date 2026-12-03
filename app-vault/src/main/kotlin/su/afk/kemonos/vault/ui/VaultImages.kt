package su.afk.kemonos.vault.ui

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import okio.Buffer
import okio.buffer
import okio.source
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.store.VaultCache
import java.io.IOException
import java.io.InputStream

/**
 * The small picture kept inside a vault file's encrypted head: a few KB from
 * Drive, decrypted in memory. Lists and tiles use it.
 *
 * @param path the file's vault path ([su.afk.kemonos.vault.files.VaultPaths]).
 */
data class VaultThumb(val path: String)

/** The whole picture: the encrypted file is fetched once (cache), decrypted as it is decoded. */
data class VaultPicture(val path: String)

@EntryPoint
@InstallIn(SingletonComponent::class)
interface VaultImagesEntryPoint {
    fun cache(): VaultCache
    fun root(): VaultRoot
}

internal fun vaultParts(context: Context): VaultImagesEntryPoint =
    EntryPointAccessors.fromApplication(context.applicationContext, VaultImagesEntryPoint::class.java)

class VaultThumbFetcher(
    private val data: VaultThumb,
    private val options: Options,
    private val parts: VaultImagesEntryPoint,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val node = parts.root().nodeOf(data.path) ?: throw IOException("not in the vault")
        val bytes = parts.cache().thumbnail(node.id) ?: throw IOException("no picture kept")
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), options.fileSystem),
            mimeType = "image/jpeg",
            dataSource = DataSource.DISK,
        )
    }

    class Factory(private val context: Context) : Fetcher.Factory<VaultThumb> {
        override fun create(data: VaultThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            VaultThumbFetcher(data, options, vaultParts(context))
    }
}

class VaultPictureFetcher(
    private val data: VaultPicture,
    private val options: Options,
    private val parts: VaultImagesEntryPoint,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val node = parts.root().nodeOf(data.path) ?: throw IOException("not in the vault")
        val reader = parts.cache().reader(node.id)
        /** Closing the decoded stream closes the encrypted file too. */
        val stream = object : InputStream() {
            val inner = reader.inputStream()
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
            override fun skip(n: Long): Long = inner.skip(n)
            override fun available(): Int = inner.available()
            override fun close() = reader.close()
        }
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), options.fileSystem),
            mimeType = reader.meta.mime,
            dataSource = DataSource.DISK,
        )
    }

    class Factory(private val context: Context) : Fetcher.Factory<VaultPicture> {
        override fun create(data: VaultPicture, options: Options, imageLoader: ImageLoader): Fetcher =
            VaultPictureFetcher(data, options, vaultParts(context))
    }
}

/** Memory-cache keys: the path and the Drive id, so a replaced file is not shown from the old picture. */
class VaultThumbKeyer(private val context: Context) : Keyer<VaultThumb> {
    override fun key(data: VaultThumb, options: Options): String =
        "vt:" + (vaultParts(context).root().nodeOf(data.path)?.id ?: data.path)
}

class VaultPictureKeyer(private val context: Context) : Keyer<VaultPicture> {
    override fun key(data: VaultPicture, options: Options): String =
        "vp:" + (vaultParts(context).root().nodeOf(data.path)?.id ?: data.path)
}
