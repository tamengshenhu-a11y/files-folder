package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Слепок содержимого папок PikPak.
 *
 * Появился, чтобы список файлов автора переживал перезапуск: до этого он жил
 * только в памяти процесса, и приложение перечитывало папку на пятнадцать
 * тысяч файлов заново после каждого запуска.
 */
val KemonoFrom24To25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `pikpak_index` (" +
                "`remotePath` TEXT NOT NULL, " +
                "`fileName` TEXT NOT NULL, " +
                "`fileId` TEXT, " +
                "`sizeBytes` INTEGER NOT NULL, " +
                "`kind` TEXT, " +
                "`phase` TEXT, " +
                "`verifiedAtMs` INTEGER NOT NULL, " +
                "`deletedAtMs` INTEGER, " +
                "PRIMARY KEY(`remotePath`, `fileName`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_pikpak_index_remotePath` " +
                "ON `pikpak_index` (`remotePath`)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_pikpak_index_remotePath_fileName` " +
                "ON `pikpak_index` (`remotePath`, `fileName`)"
        )
    }
}
