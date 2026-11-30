package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * История распаковки архивов.
 *
 * Пост, чей архив остался запакованным, записан выгруженным и пропускается
 * навсегда. Таблица нужна, чтобы такой пост можно было взять заново, когда
 * подбор пароля станет умнее.
 */
val KemonoFrom30To31 = object : Migration(30, 31) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `post_archives` (" +
                "`postKey` TEXT NOT NULL, " +
                "`archiveName` TEXT NOT NULL, " +
                "`creatorName` TEXT NOT NULL, " +
                "`postId` TEXT NOT NULL, " +
                "`postTitle` TEXT NOT NULL, " +
                "`unpacked` INTEGER NOT NULL, " +
                "`candidates` INTEGER NOT NULL, " +
                "`unpackRevision` INTEGER NOT NULL, " +
                "`recordedAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`postKey`, `archiveName`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_post_archives_unpacked` " +
                "ON `post_archives` (`unpacked`)"
        )
    }
}
