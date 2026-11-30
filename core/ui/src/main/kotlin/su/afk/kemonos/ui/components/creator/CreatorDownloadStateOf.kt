package su.afk.kemonos.ui.components.creator

import su.afk.kemonos.ui.date.toEpochMillisOrNull

/**
 * Собирает метку загрузки для карточки автора.
 *
 * Незагруженным считается автор, которого либо не качали вовсе, либо он
 * опубликовал что-то после последней выгрузки: дата верхнего поста тогда
 * оказывается новее записи о загрузке, и метка возвращается.
 *
 * @param downloadedAtMs когда автора выгружали; null — ни разу.
 * @param lastPostDate дата последнего поста автора, как её отдаёт источник.
 */
fun creatorDownloadStateOf(downloadedAtMs: Long?, lastPostDate: String?): CreatorDownloadState {
    if (downloadedAtMs == null) return CreatorDownloadState(downloadedAtMs = null, pending = true)

    val lastPostMs = lastPostDate?.toEpochMillisOrNull()

    return CreatorDownloadState(
        downloadedAtMs = downloadedAtMs,
        /** Дату поста разобрать не удалось — не показываем метку впустую. */
        pending = lastPostMs != null && lastPostMs > downloadedAtMs,
    )
}
