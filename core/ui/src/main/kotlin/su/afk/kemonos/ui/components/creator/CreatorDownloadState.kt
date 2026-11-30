package su.afk.kemonos.ui.components.creator

/**
 * Что список авторов знает о массовой загрузке автора.
 *
 * @param downloadedAtMs когда автора выгружали целиком; null — ни разу.
 * @param pending есть посты, которых в облаке ещё нет: либо автора не качали
 *        вовсе, либо после последней выгрузки он опубликовал что-то новое.
 */
data class CreatorDownloadState(
    val downloadedAtMs: Long?,
    val pending: Boolean,
)
