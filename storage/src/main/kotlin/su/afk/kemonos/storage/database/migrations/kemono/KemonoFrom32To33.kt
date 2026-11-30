package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Сколько файлов вышло из архива.
 *
 * Архив в облаке убирался сразу, как его содержимое встало в очередь на
 * выгрузку, — то есть задолго до того, как оно там оказывалось. У источника
 * этих файлов давно нет, так что оборвись выгрузка в этом промежутке, взять
 * их было бы уже неоткуда. Число нужно, чтобы убирать архив по факту: когда
 * все его файлы видны в облачной папке.
 */
val KemonoFrom32To33 = object : Migration(32, 33) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `post_archives` ADD COLUMN `entryCount` INTEGER NOT NULL DEFAULT 0")
    }
}
