package su.afk.kemonos.storage.database.migrations.kemono

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Текст поста в слепке ленты.
 *
 * Пароль к архиву авторы пишут в теле поста, и лента его отдаёт — а слепок
 * терял: страница, поднятая из кэша, приходила с пустым текстом. Пароль искать
 * было негде, архив уезжал в облако запакованным, и виноватой выглядела
 * распаковка.
 */
val KemonoFrom31To32 = object : Migration(31, 32) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `creator_posts_cache` ADD COLUMN `content` TEXT")
    }
}
