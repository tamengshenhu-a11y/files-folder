package su.afk.kemonos.vault.store

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import su.afk.kemonos.vault.crypto.VaultReader
import su.afk.kemonos.vault.files.extensionOf
import java.io.FileNotFoundException

/**
 * Hands vault files to other apps (video players, PDF readers, the share
 * sheet) as content://<package>.vault/<drive id>/<name>.
 *
 * The other app reads through a pipe-like descriptor: every read is answered
 * by decrypting the needed piece of the encrypted copy in memory
 * ([StorageManager.openProxyFileDescriptor]), with seeking. No plain copy is
 * written. Only apps this app grants a link to can open one (not exported).
 */
class VaultProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Parts {
        fun cache(): VaultCache
        fun index(): VaultIndex
    }

    private val parts: Parts by lazy {
        EntryPointAccessors.fromApplication(context!!.applicationContext, Parts::class.java)
    }

    private val handler: Handler by lazy {
        Handler(HandlerThread("vault-provider").apply { start() }.looper)
    }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = mimeOf(nameOf(uri))

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val id = idOf(uri)
        val name = nameOf(uri)
        val size = parts.index().tree.value?.node(id)?.size ?: -1L
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { column ->
                when (column) {
                    OpenableColumns.DISPLAY_NAME -> name
                    OpenableColumns.SIZE -> size.takeIf { it >= 0 }
                    else -> null
                }
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        val id = idOf(uri)
        /** Called on a binder thread: waiting for the download here is allowed. */
        val reader = try {
            runBlocking { parts.cache().reader(id) }
        } catch (error: Exception) {
            throw FileNotFoundException(error.message ?: "not available")
        }
        val storage = context!!.getSystemService(StorageManager::class.java)
        return try {
            storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, Callback(reader), handler)
        } catch (error: Exception) {
            /** No descriptor: nobody would ever close the reader's file. */
            reader.close()
            throw FileNotFoundException(error.message ?: "not available")
        }
    }

    private class Callback(private val reader: VaultReader) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = reader.plainSize

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
            val n = reader.read(offset, data, 0, size)
            if (n < 0) 0 else n
        } catch (error: Exception) {
            throw ErrnoException("read", OsConstants.EIO)
        }

        override fun onRelease() = reader.close()
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        fun authority(context: Context) = "${context.packageName}.vault"

        fun uriFor(context: Context, id: String, name: String): Uri =
            Uri.Builder().scheme("content").authority(authority(context)).appendPath(id).appendPath(name).build()

        fun mimeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name)) ?: "application/octet-stream"

        private fun idOf(uri: Uri): String = uri.pathSegments.getOrNull(0) ?: throw FileNotFoundException("no id")
        private fun nameOf(uri: Uri): String = uri.pathSegments.getOrNull(1) ?: "file"
    }
}
