package su.afk.kemonos.pikpak.data.local

import android.content.Context
import java.io.File

/**
 * Где лежат черновики постов.
 *
 * Раньше путь собирали в четырёх местах, и загрузчик складывал файлы в
 * `cache/pikpak/pikpak_prepare`, а уборка чистила `cache/pikpak_prepare` —
 * каталог, в котором лежали только распакованные архивы. Скачанное не удалял
 * никто, и кэш дорос до двадцати четырёх гигабайт.
 */
internal object PikPakCachePaths {

    /** Каталог загрузчика: он же корень всего, что фича кладёт в кэш. */
    const val ROOT = "pikpak"

    const val DRAFTS = "pikpak_prepare"

    /** Корень черновиков — тот самый, куда пишет загрузчик. */
    fun drafts(context: Context): File = File(context.cacheDir, "$ROOT/$DRAFTS")

    /** Черновики одного поста. */
    fun postDrafts(context: Context, postId: String): File = File(drafts(context), postId)

    /** Путь для загрузчика: он принимает его относительно своего корня. */
    fun downloadSubDir(postId: String): String = "$DRAFTS/$postId"
}

/** Сколько занимает дерево каталога. Отсутствующий каталог — ноль. */
internal fun File.sizeBytes(): Long =
    if (!exists()) 0L else walkBottomUp().sumOf { if (it.isFile) it.length() else 0L }
