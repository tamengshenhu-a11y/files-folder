package su.afk.kemonos.pikpak.data.local

import android.net.Uri

/** Локальная копия файла: то, что уже лежит на устройстве и готово к отдаче. */
internal data class LocalFile(
    val uri: Uri,
    val sizeBytes: Long,
    val mimeType: String?,
    val displayName: String,
    /**
     * Копия создана только ради загрузки и подлежит удалению после неё.
     * Файл, положенный в общие «Загрузки», удалять нельзя — его просил пользователь.
     */
    val temporary: Boolean,
)
