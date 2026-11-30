package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Очередь массовых загрузок и список не доехавших постов.
 *
 * Обе жили только в памяти процесса: заявки пропадали вместе с ним, а посты,
 * из которых не удалось забрать ни одного файла, не оставляли следа нигде,
 * кроме лога.
 */
val KemonoFrom25To26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `bulk_download_queue` (" +
                "`key` TEXT NOT NULL, " +
                "`service` TEXT NOT NULL, " +
                "`creatorId` TEXT NOT NULL, " +
                "`creatorName` TEXT NOT NULL, " +
                "`zipFlat` INTEGER NOT NULL, " +
                "`createdAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`key`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `bulk_download_failures` (" +
                "`id` TEXT NOT NULL, " +
                "`service` TEXT NOT NULL, " +
                "`creatorName` TEXT NOT NULL, " +
                "`postId` TEXT NOT NULL, " +
                "`postTitle` TEXT NOT NULL, " +
                "`reason` TEXT NOT NULL, " +
                "`permanent` INTEGER NOT NULL, " +
                "`failedAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_bulk_download_failures_failedAtMs` " +
                "ON `bulk_download_failures` (`failedAtMs`)"
        )
    }
}
