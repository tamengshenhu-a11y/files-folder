package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Файлы, которых у источника больше нет.
 *
 * Таблица с таким именем уже была — её завела и унесла с собой отменённая
 * перестройка очереди. Миграция до 29 её сносит, так что здесь она заводится
 * заново и начинается с пустого места.
 */
val KemonoFrom34To35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `dead_source_files` (" +
                "`url` TEXT NOT NULL, " +
                "`httpCode` INTEGER NOT NULL, " +
                "`failedAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`url`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_dead_source_files_failedAtMs` " +
                "ON `dead_source_files` (`failedAtMs`)"
        )
    }
}
