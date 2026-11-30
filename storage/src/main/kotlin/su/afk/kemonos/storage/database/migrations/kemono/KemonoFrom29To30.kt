package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Собственная запись о выгруженных постах.
 *
 * До неё «пост уже в облаке» выводилось из имён файлов в чужой папке, и
 * заново скачивался целый автор, стоило совпадению сорваться. Таблица пустая:
 * заполнится сама — сверкой с облаком там, где записи ещё нет.
 */
val KemonoFrom29To30 = object : Migration(29, 30) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `post_uploads` (" +
                "`id` TEXT NOT NULL, " +
                "`creatorKey` TEXT NOT NULL, " +
                "`postId` TEXT NOT NULL, " +
                "`fileCount` INTEGER NOT NULL, " +
                "`uploadedAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_post_uploads_creatorKey` " +
                "ON `post_uploads` (`creatorKey`)"
        )
    }
}
