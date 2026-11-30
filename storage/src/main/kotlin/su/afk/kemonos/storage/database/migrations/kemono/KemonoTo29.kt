package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Возврат к схеме версии 26.
 *
 * Реестр мёртвых ссылок и отметка обхода ленты появились в 27 и 28 вместе с
 * перестройкой очереди. Перестройку пришлось отменить, а база у тех, кто успел
 * её поставить, осталась на 28: назад Room не ходит. Отсюда версия 29 с той же
 * схемой, что была на 26, — данные при этом остаются на месте.
 */
private fun SupportSQLiteDatabase.restoreSchema26() {
    execSQL("DROP TABLE IF EXISTS `dead_source_files`")

    /**
     * Столбец убирается пересозданием таблицы: `DROP COLUMN` есть не во всех
     * версиях SQLite, с которыми приложение может встретиться.
     */
    execSQL("DROP TABLE IF EXISTS `bulk_download_queue_old`")
    execSQL("ALTER TABLE `bulk_download_queue` RENAME TO `bulk_download_queue_old`")
    execSQL(
        "CREATE TABLE IF NOT EXISTS `bulk_download_queue` (" +
            "`key` TEXT NOT NULL, " +
            "`service` TEXT NOT NULL, " +
            "`creatorId` TEXT NOT NULL, " +
            "`creatorName` TEXT NOT NULL, " +
            "`zipFlat` INTEGER NOT NULL, " +
            "`createdAtMs` INTEGER NOT NULL, " +
            "PRIMARY KEY(`key`))"
    )
    execSQL(
        "INSERT INTO `bulk_download_queue` " +
            "(`key`, `service`, `creatorId`, `creatorName`, `zipFlat`, `createdAtMs`) " +
            "SELECT `key`, `service`, `creatorId`, `creatorName`, `zipFlat`, `createdAtMs` " +
            "FROM `bulk_download_queue_old`"
    )
    execSQL("DROP TABLE `bulk_download_queue_old`")
}

val KemonoFrom26To29 = object : Migration(26, 29) {
    override fun migrate(db: SupportSQLiteDatabase) = db.restoreSchema26()
}

val KemonoFrom27To29 = object : Migration(27, 29) {
    override fun migrate(db: SupportSQLiteDatabase) = db.restoreSchema26()
}

val KemonoFrom28To29 = object : Migration(28, 29) {
    override fun migrate(db: SupportSQLiteDatabase) = db.restoreSchema26()
}
