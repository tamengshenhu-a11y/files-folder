package su.afk.kemonos.browseextract.layers

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException

/** Which files the layer viewer opens. */
object LayerFiles {
    private val EXTENSIONS = setOf("psd", "psb", "clip")

    fun isLayered(file: File): Boolean = file.isFile && file.extension.lowercase() in EXTENSIONS

    fun isLayeredName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /** Reads the layer tree; pixels come later. Call off the main thread; close the result. */
    fun open(file: File, cacheDir: File): LayerDoc = when {
        PsdReader.isPsd(file) -> PsdReader.read(file)
        ClipReader.isClip(file) -> ClipReader.read(
            file = file,
            work = File(cacheDir, "clip"),
            openDatabase = ::AndroidClipDatabase,
            decodePng = ::decodePng,
        )
        else -> throw IOException("PSD でも CLIP でもありません")
    }

    private fun decodePng(data: ByteArray): Triple<Int, Int, IntArray>? {
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val out = Triple(bitmap.width, bitmap.height, pixels)
        bitmap.recycle()
        return out
    }
}

/** A CLIP file's database, opened read-only from its copy. */
class AndroidClipDatabase(file: File) : ClipDatabase {
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    override fun tables(): Set<String> = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    override fun rows(table: String): List<Map<String, Any?>> =
        db.rawQuery("SELECT * FROM \"${table.replace("\"", "\"\"")}\"", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add((0 until c.columnCount).associate { i -> c.getColumnName(i) to value(c, i) })
                }
            }
        }

    private fun value(c: Cursor, i: Int): Any? = when (c.getType(i)) {
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
        Cursor.FIELD_TYPE_STRING -> c.getString(i)
        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
        else -> null
    }

    override fun close() = db.close()
}
