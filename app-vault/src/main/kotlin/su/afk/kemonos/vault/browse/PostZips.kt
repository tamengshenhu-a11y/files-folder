package su.afk.kemonos.vault.browse

import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.ListFilter
import su.afk.kemonos.vault.files.Listing
import su.afk.kemonos.vault.files.NaturalOrder
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.files.SortOrder

/**
 * How the zips of a post show in Browse: one choice for every post, beside
 * the sort chip, kept until changed.
 *
 * A zip here is a folder inside a post. Unpacking puts an archive's files in
 * a folder named like the archive (the default, and what downloads get), so
 * a post that had one zip holds one folder. Google Drive folders a post links
 * to are folders in the post too, and are treated the same way.
 *
 * Nothing in the vault is moved or renamed: both are ways of showing it.
 */
enum class ZipView(val label: String, val title: String, val detail: String) {
    /** The zips' files are the post's files: in its tiles, the strip under its row and the viewer. */
    EXPAND(
        label = "展開",
        title = "投稿内で展開",
        detail = "zip の中身を投稿のファイルとして並べます。並びは 画像 → zip → GIF → 動画 → PDF → その他 で、" +
            "zip の中身は単体のファイルの続きに名前の番号順で入ります。",
    ),

    /** One button per zip beside the post's name: a press shows that zip instead of the post's own files. */
    BUTTONS(
        label = "ボタン",
        title = "ボタンで切り替え",
        detail = "投稿名の横に zip の数だけボタンを出します。押すと表示がその zip の中身に切り替わり、" +
            "もう一度押すと投稿のファイルに戻ります。",
    );

    companion object {
        val DEFAULT = EXPAND

        fun of(name: String?): ZipView = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * One zip of a post, for its button.
 *
 * @param path the zip's folder.
 * @param label "zip", or "zip1", "zip2" … in name order when the post has several.
 * @param files files in it, at any depth.
 */
data class PostZip(val path: String, val name: String, val label: String, val files: Int)

/** Which files a post's list, tiles or viewer shows. */
sealed interface PostScope {
    /** The folder's own files: every folder that is not a post, and a post showing its own files. */
    data object Own : PostScope

    /** The post's own files and every file of its zips ([ZipView.EXPAND]). */
    data object Expanded : PostScope

    /** The files of one zip of the post ([ZipView.BUTTONS]). */
    data class Zip(val path: String) : PostScope
}

/** The rules of [ZipView]. Plain data: testable off-device. */
object PostZips {

    const val IMAGE = 1
    const val ZIP = 2
    const val GIF = 3
    const val VIDEO = 4
    const val PDF = 5
    const val OTHER = 6

    /**
     * Group of a post's own file (or folder) in the expanded post:
     * 1 picture, 2 zip, 3 GIF, 4 video, 5 PDF, 6 anything else.
     * An archive that is not unpacked stands in the zip group as itself.
     */
    fun rank(entry: Entry): Int = when {
        entry.isDirectory -> ZIP
        entry.family == FormatFamily.IMAGE -> IMAGE
        entry.family == FormatFamily.ARCHIVE -> ZIP
        entry.family == FormatFamily.GIF -> GIF
        entry.family == FormatFamily.VIDEO -> VIDEO
        entry.extension == "pdf" -> PDF
        else -> OTHER
    }

    /**
     * The files of the post at [postPath] with its zips expanded, in the
     * post's order: its own pictures; then its zips, in the order of their
     * names, each with all of its files; then its GIFs, videos, PDFs and the
     * rest. Every group is in name order with numbers read as numbers, the
     * order the downloader numbered the post's files in, so a zip's files
     * follow on from the pictures beside it. Inside a zip the files go by
     * their path in it, so a folder of the zip stays together.
     *
     * Files right in [postPath] are the post's own; one further down belongs
     * to the zip (the folder of the post) it is in. Folders are left out.
     */
    fun expanded(postPath: String, files: List<Entry>): List<Entry> {
        val inside = "$postPath/"
        val own = ArrayList<Entry>()
        /** Zip folder name -> its files, each with its path inside the zip. */
        val zips = LinkedHashMap<String, MutableList<Pair<String, Entry>>>()
        for (file in files) {
            if (file.isDirectory) continue
            val relative = if (file.path.startsWith(inside)) file.path.substring(inside.length) else null
            val slash = relative?.indexOf('/') ?: -1
            if (relative == null || slash < 0) {
                own += file
            } else {
                zips.getOrPut(relative.substring(0, slash)) { ArrayList() } += relative.substring(slash + 1) to file
            }
        }
        val groups = own.groupBy(::rank)
        val zipGroup = (
            groups[ZIP].orEmpty().map { archive -> archive.name to listOf(archive) } +
                zips.map { (name, inZip) -> name to inZip.sortedWith(byFirst).map { it.second } }
            )
            .sortedWith(byFirst)
            .flatMap { it.second }
        return (IMAGE..OTHER).flatMap { rank ->
            if (rank == ZIP) zipGroup else groups[rank].orEmpty().sortedWith(byName)
        }
    }

    /**
     * The expanded post in a level's sort and filter. By name it is the
     * post's order ([expanded]); Z→A turns all of it round. By date, size or
     * format all files go together in that order, as in any other list. The
     * filter (formats, part of the name) applies to every file, the zips' too.
     */
    fun arrange(postPath: String, files: List<Entry>, order: SortOrder, filter: ListFilter): List<Entry> {
        val kept = Listing.arrange(files.filter { !it.isDirectory }, order, filter)
        if (order.key != SortKey.NAME) return kept
        val ordered = expanded(postPath, kept)
        return if (order.ascending) ordered else ordered.asReversed()
    }

    /**
     * The files of one zip (or any folder) at any depth: by name, in the
     * order of their path in it, so the files of a folder in the zip stay
     * together; otherwise as any list.
     */
    fun arrangeWithin(folderPath: String, files: List<Entry>, order: SortOrder, filter: ListFilter): List<Entry> {
        val kept = Listing.arrange(files.filter { !it.isDirectory }, order, filter)
        if (order.key != SortKey.NAME) return kept
        val inside = "$folderPath/"
        val sorted = kept.sortedWith { a, b -> NaturalOrder.compare(a.path.removePrefix(inside), b.path.removePrefix(inside)) }
        return if (order.ascending) sorted else sorted.asReversed()
    }

    /**
     * A post's zips, for its buttons: the folders among its [children], in
     * name order, labelled "zip" when there is one and "zip1", "zip2" … when
     * there are several.
     *
     * @param filesIn files in a folder, at any depth.
     */
    fun zipsOf(children: List<Entry>, filesIn: (Entry) -> Int): List<PostZip> {
        val folders = children.filter { it.isDirectory }.sortedWith(byName)
        return folders.mapIndexed { index, folder ->
            PostZip(
                path = folder.path,
                name = folder.name,
                label = if (folders.size == 1) "zip" else "zip${index + 1}",
                files = filesIn(folder),
            )
        }
    }

    /** The zip shown for a post: the one chosen, while it is still there. */
    fun shown(chosen: String?, zips: List<PostZip>): PostZip? = chosen?.let { path -> zips.firstOrNull { it.path == path } }

    /** A zip's button pressed: that zip, or back to the post's own files when it was the one shown. */
    fun toggle(shown: String?, pressed: String): String? = if (shown == pressed) null else pressed

    /**
     * What a folder shows.
     *
     * @param isPost the folder is a post (what is in it is on the ファイル level).
     * @param chosenZip the zip chosen for it with [ZipView.BUTTONS], if it is still there.
     */
    fun scopeOf(view: ZipView, isPost: Boolean, chosenZip: String?): PostScope = when {
        !isPost -> PostScope.Own
        view == ZipView.EXPAND -> PostScope.Expanded
        chosenZip != null -> PostScope.Zip(chosenZip)
        else -> PostScope.Own
    }

    /** Files of [scope] at [folderPath] in a level's sort and filter. */
    fun arrangeIn(scope: PostScope, folderPath: String, files: List<Entry>, order: SortOrder, filter: ListFilter): List<Entry> =
        when (scope) {
            PostScope.Own -> Listing.arrange(files, order, filter)
            PostScope.Expanded -> arrange(folderPath, files, order, filter)
            is PostScope.Zip -> arrangeWithin(scope.path, files, order, filter)
        }

    /** Keeps scroll positions apart: a post's own files, its expanded files and each zip have their own. */
    fun memoryTag(scope: PostScope): String = when (scope) {
        PostScope.Own -> ""
        PostScope.Expanded -> "|zips"
        is PostScope.Zip -> "|zip:" + scope.path.substringAfterLast('/')
    }

    private val byName = Comparator<Entry> { a, b -> NaturalOrder.compare(a.name, b.name) }
    private val byFirst = Comparator<Pair<String, *>> { a, b -> NaturalOrder.compare(a.first, b.first) }
}
