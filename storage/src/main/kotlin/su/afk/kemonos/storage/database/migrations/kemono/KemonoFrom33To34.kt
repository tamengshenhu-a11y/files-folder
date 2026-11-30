package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Метки, которыми ограничена заявка на массовую загрузку.
 *
 * Заявка переживает перезапуск, поэтому отбор по меткам обязан лежать рядом с
 * ней: иначе после смерти процесса автор докачался бы целиком.
 */
val KemonoFrom33To34 = object : Migration(33, 34) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `bulk_download_queue` ADD COLUMN `tags` TEXT NOT NULL DEFAULT ''")
    }
}
