package su.afk.kemonos.pawchive.download

/**
 * Номер запуска очереди.
 *
 * Отмена увеличивает номер. Работа, которая успела прочитать старый номер,
 * больше не имеет права ставить файлы — ни в этом процессе, ни после
 * перезапуска. Новый номер выдаётся только явному запуску.
 */
class DownloadGeneration(
    private val read: () -> Int,
    private val write: (Int) -> Unit,
) {
    fun current(): Int = read()

    fun cancel() {
        write(read() + 1)
    }

    fun isCurrent(token: Int): Boolean = token == read()
}

/**
 * Ставить файл в очередь или нет.
 *
 * Отменённый запуск не ставит ничего. Ссылка, которая уже в списке или
 * помечена как забытая (в том числе после 404), тоже не ставится.
 */
fun shouldEnqueueDownload(runIsCurrent: Boolean, url: String, blockedUrls: Set<String>): Boolean =
    runIsCurrent && url.substringBefore('?') !in blockedUrls
