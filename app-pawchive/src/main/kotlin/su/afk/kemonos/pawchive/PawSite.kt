package su.afk.kemonos.pawchive

import su.afk.kemonos.domain.SelectedSite

/**
 * Эта сборка работает с одним источником — Pawchive.
 *
 * Выбор источника в основном приложении есть везде. Здесь выбирать не из чего,
 * и вместо разветвлений по сайту всюду стоит эта константа.
 */
object PawSite {
    val SITE: SelectedSite = SelectedSite.P

    /**
     * Имя папки на общем накопителе.
     *
     * Системный загрузчик кладёт файл в Downloads/<имя>/…, а после завершения
     * файл переносится на уровень выше: /<имя>/<автор>/<пост>/.
     * Имя читает общий загрузчик из настроек, поэтому раскладка папок та же.
     */
    const val DOWNLOAD_ROOT: String = "KemonosPawchive"
}
