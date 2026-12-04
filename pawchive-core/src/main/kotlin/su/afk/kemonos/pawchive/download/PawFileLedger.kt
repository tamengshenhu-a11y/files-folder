package su.afk.kemonos.pawchive.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import su.afk.kemonos.domain.models.PostDomain
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Чем файл является на сервере, независимо от того, как его назвали у нас.
 *
 * Пути файлов вида `/ab/cd/<sha256>.png`: имя — хеш содержимого. По нему один
 * и тот же файл узнаётся с любого файлового хоста (n1, n3 …), под любым нашим
 * именем (`0000_…` у одиночного поста, `0012_…` у всего автора) и даже когда
 * его же приложили к другому посту.
 */
object FileIdentity {
    private val HASH = Regex("""^[0-9a-fA-F]{32,128}$""")

    /** @param urlOrPath ссылка на файл или путь вложения из поста. null — не файл. */
    fun keyOf(urlOrPath: String?): String? {
        val raw = urlOrPath?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val withoutQuery = raw.substringBefore('#').substringBefore('?')
        /**
         * Файл Google Drive — по его id: `gdrive://file/<id>` и `gdrive://doc/<тип>/<id>`.
         * Регистр не трогаем: в id Drive он значим. Учётная запись в `?acct=`
         * не важна — тот же файл через другую запись всё тот же файл.
         */
        if (withoutQuery.startsWith(su.afk.kemonos.pawchive.drive.DriveUri.SCHEME)) {
            val path = withoutQuery.removePrefix(su.afk.kemonos.pawchive.drive.DriveUri.SCHEME).trim('/')
            return if (path.isEmpty()) null else "g:$path"
        }
        val path = withoutQuery.substringAfter("://", withoutQuery).let { rest ->
            if (withoutQuery.contains("://")) "/" + rest.substringAfter('/', "") else rest
        }
        val leaf = path.substringAfterLast('/')
        if (leaf.isEmpty()) return null
        val stem = leaf.substringBeforeLast('.', leaf)
        return if (HASH.matches(stem)) "h:" + stem.lowercase() else "p:" + path.lowercase()
    }

    /** Ключи всех файлов поста: обложка и вложения, без повторов. */
    fun keysOf(post: PostDomain): Set<String> = buildSet {
        post.file?.path?.let(::keyOf)?.let(::add)
        post.attachments.forEach { attachment -> keyOf(attachment.path)?.let(::add) }
    }
}

/**
 * Что уже скачано, навсегда.
 *
 * Список загрузок для этого не годится: его чистят руками, а архив после
 * распаковки удаляется вовсе. Без этой отметки повторный запуск автора,
 * пост, скачанный сначала отдельно, или две очереди сразу снова забирали бы
 * те же файлы. Хранится только ключ ([FileIdentity]); ни ссылок с хостом,
 * ни имён здесь нет.
 */
@Singleton
class PawFileLedger internal constructor(private val file: File) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "paw-downloaded.txt"))

    private val keys: MutableSet<String> by lazy {
        runCatching { file.readLines().filter { it.isNotBlank() }.toHashSet() }.getOrDefault(HashSet())
    }

    /** Файлы, которые сейчас ставит в очередь кто-то из воркеров этого процесса. */
    private val inFlight = HashSet<String>()

    private val _count = MutableStateFlow(-1)

    /** Сколько файлов отмечено. Меняется при каждой отметке — экраны по нему обновляются. */
    val count: StateFlow<Int> = _count.asStateFlow()

    @Synchronized
    fun contains(urlOrPath: String?): Boolean {
        val key = FileIdentity.keyOf(urlOrPath) ?: return false
        return key in keys
    }

    @Synchronized
    fun containsKey(key: String): Boolean = key in keys

    /** Запись в файл идёт под своим замком: проверки [contains] не ждут диска. Порядок: [fileLock], затем this. */
    private val fileLock = Any()

    fun record(urlOrPath: String?) {
        val key = FileIdentity.keyOf(urlOrPath) ?: return
        synchronized(fileLock) {
            val added = synchronized(this) { keys.add(key).also { if (it) _count.value = keys.size } }
            if (added) runCatching { file.appendText(key + "\n") }
        }
    }

    /**
     * Берёт файл себе, пока его ставят в очередь.
     *
     * false — он уже скачан или его прямо сейчас ставит другой воркер.
     */
    @Synchronized
    fun claim(urlOrPath: String?): Boolean {
        val key = FileIdentity.keyOf(urlOrPath) ?: return true
        if (key in keys) return false
        return inFlight.add(key)
    }

    /** После отмены очереди: следующий запуск снова может взять незаконченные файлы. */
    @Synchronized
    fun releaseClaims() {
        inFlight.clear()
    }

    @Synchronized
    fun size(): Int = keys.size.also { if (_count.value < 0) _count.value = it }

    /** How many of [keys] are recorded. */
    @Synchronized
    fun countOf(keys: Collection<String>): Int = keys.count { it in this.keys }

    /**
     * Forgets [keys] only (one creator's files, say): the next run downloads
     * them again. The file is written anew, whole, through a temporary file,
     * so a stop halfway leaves the old list. Returns how many were recorded.
     */
    fun forget(keys: Collection<String>): Int = synchronized(fileLock) {
        val (removed, left) = synchronized(this) {
            val removed = keys.count { this.keys.remove(it) }
            inFlight.removeAll(keys.toSet())
            if (removed > 0) _count.value = this.keys.size
            removed to this.keys.toList()
        }
        if (removed > 0) {
            val temp = File(file.parentFile, file.name + ".tmp")
            runCatching {
                temp.writeText(if (left.isEmpty()) "" else left.joinToString("\n", postfix = "\n"))
                if (!temp.renameTo(file)) {
                    file.delete()
                    temp.renameTo(file)
                }
            }
        }
        removed
    }

    /** Забыть всё: следующий запуск снова скачает то, чего нет на месте. */
    fun clear() = synchronized(fileLock) {
        synchronized(this) {
            keys.clear()
            inFlight.clear()
            file.delete()
            _count.value = 0
        }
    }
}
