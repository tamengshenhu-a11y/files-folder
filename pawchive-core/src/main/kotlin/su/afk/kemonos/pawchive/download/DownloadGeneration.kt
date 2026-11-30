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
 * Сколько раз очередь ещё может упасть с ошибкой и начаться заново.
 *
 * Считаются только ошибки. Счётчик запусков WorkManager для этого не годится:
 * он растёт и тогда, когда процесс убили снаружи — обновлением приложения,
 * нехваткой памяти. После пары обновлений посреди большой загрузки первая же
 * сетевая ошибка обрывала её насовсем.
 *
 * @param maxRetries сколько повторов после ошибок, всего.
 */
class RetryBudget(
    private val read: (String) -> Int,
    private val write: (String, Int?) -> Unit,
    private val maxRetries: Int,
) {
    /** Отмечает ошибку очереди [name]. true — можно попробовать ещё раз. */
    fun failed(name: String): Boolean {
        val failures = read(name) + 1
        return if (failures <= maxRetries) {
            write(name, failures)
            true
        } else {
            write(name, null)
            false
        }
    }

    /** Очередь закончилась (удачно или нет): следующая начнёт счёт с нуля. */
    fun reset(name: String) = write(name, null)
}

/**
 * Ставить файл в очередь или нет.
 *
 * Отменённый запуск не ставит ничего. Ссылка, которая уже в списке или
 * помечена как забытая (в том числе после 404), тоже не ставится.
 */
fun shouldEnqueueDownload(runIsCurrent: Boolean, url: String, blockedUrls: Set<String>): Boolean =
    runIsCurrent && url.substringBefore('?') !in blockedUrls
