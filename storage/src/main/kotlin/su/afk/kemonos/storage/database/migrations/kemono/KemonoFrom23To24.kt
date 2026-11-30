package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val KemonoFrom23To24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `pikpak_transfers` (" +
                    "`id` TEXT NOT NULL, " +
                    "`sourceUrl` TEXT NOT NULL, " +
                    "`fileName` TEXT NOT NULL, " +
                    "`remotePath` TEXT NOT NULL, " +
                    "`site` TEXT, " +
                    "`service` TEXT, " +
                    "`creatorName` TEXT, " +
                    "`postId` TEXT, " +
                    "`postTitle` TEXT, " +
                    "`status` TEXT NOT NULL, " +
                    "`localUri` TEXT, " +
                    "`sizeBytes` INTEGER NOT NULL, " +
                    "`progressBytes` INTEGER NOT NULL, " +
                    "`gcid` TEXT, " +
                    "`remoteFileId` TEXT, " +
                    "`instantUpload` INTEGER NOT NULL, " +
                    "`errorMessage` TEXT, " +
                    "`attempt` INTEGER NOT NULL, " +
                    "`createdAtMs` INTEGER NOT NULL, " +
                    "`updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_pikpak_transfers_createdAtMs` " +
                    "ON `pikpak_transfers` (`createdAtMs`)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_pikpak_transfers_status` " +
                    "ON `pikpak_transfers` (`status`)"
        )
    }
}
