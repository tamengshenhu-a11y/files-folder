package su.afk.kemonos.pikpak.data.dto.drive

import com.google.gson.annotations.SerializedName

internal const val KIND_FILE = "drive#file"
internal const val KIND_FOLDER = "drive#folder"

internal const val UPLOAD_TYPE_RESUMABLE = "UPLOAD_TYPE_RESUMABLE"
internal const val PHASE_COMPLETE = "PHASE_TYPE_COMPLETE"

/** Хранилище, в которое клиент готов лить байты. */
internal data class ResumableProviderDto(
    @SerializedName("provider") val provider: String = PROVIDER_ALIYUN,
)

private const val PROVIDER_ALIYUN = "PROVIDER_ALIYUN"

/**
 * Создание файла.
 *
 * Если [hash] уже известен серверу, файл «долетает» мгновенно и байты
 * передавать не нужно: ответ приходит без блока `resumable`.
 *
 * Хранилище называется прямо в запросе. Без него сервер на незнакомый хэш
 * заводит запись и оставляет её в PHASE_TYPE_PENDING: клиенту некуда лить
 * байты, а файла в папке так и не появляется.
 */
internal data class CreateFileRequestDto(
    @SerializedName("kind") val kind: String = KIND_FILE,
    @SerializedName("name") val name: String,
    @SerializedName("size") val size: Long,
    @SerializedName("hash") val hash: String,
    @SerializedName("upload_type") val uploadType: String = UPLOAD_TYPE_RESUMABLE,
    @SerializedName("resumable") val resumable: ResumableProviderDto = ResumableProviderDto(),
    @SerializedName("folder_type") val folderType: String = "",
    @SerializedName("parent_id") val parentId: String,
)

internal data class BatchIdsRequestDto(
    @SerializedName("ids") val ids: List<String>,
)

internal data class CreateFolderRequestDto(
    @SerializedName("kind") val kind: String = KIND_FOLDER,
    @SerializedName("name") val name: String,
    @SerializedName("parent_id") val parentId: String,
)

internal data class FileDto(
    @SerializedName("id") val id: String? = null,
    @SerializedName("kind") val kind: String? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("size") val size: String? = null,
    @SerializedName("hash") val hash: String? = null,
    @SerializedName("parent_id") val parentId: String? = null,
    @SerializedName("trashed") val trashed: Boolean? = null,

    /**
     * Состояние файла на стороне PikPak.
     *
     * Созданная запись ещё не значит, что файл есть: пока фаза не
     * PHASE_TYPE_COMPLETE, в папке его не видно.
     */
    @SerializedName("phase") val phase: String? = null,
)

/**
 * Ссылка на скачивание файла, уже лежащего в облаке.
 *
 * Отдаётся не в списке папки, а только по запросу конкретного файла, и живёт
 * недолго — брать её надо непосредственно перед скачиванием.
 */
internal data class FileDetailDto(
    @SerializedName("id") val id: String? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("size") val size: String? = null,
    @SerializedName("web_content_link") val webContentLink: String? = null,
    @SerializedName("medias") val medias: List<MediaDto>? = null,
)

internal data class MediaDto(
    @SerializedName("link") val link: MediaLinkDto? = null,
)

internal data class MediaLinkDto(
    @SerializedName("url") val url: String? = null,
)

/** STS-креды Aliyun OSS, выданные под конкретную загрузку. */
internal data class ResumableParamsDto(
    @SerializedName("access_key_id") val accessKeyId: String? = null,
    @SerializedName("access_key_secret") val accessKeySecret: String? = null,
    @SerializedName("security_token") val securityToken: String? = null,
    @SerializedName("bucket") val bucket: String? = null,
    @SerializedName("endpoint") val endpoint: String? = null,
    @SerializedName("key") val key: String? = null,
    @SerializedName("expiration") val expiration: String? = null,
)

internal data class ResumableDto(
    @SerializedName("kind") val kind: String? = null,
    @SerializedName("provider") val provider: String? = null,
    @SerializedName("params") val params: ResumableParamsDto? = null,
)

internal data class CreateFileResponseDto(
    @SerializedName("upload_type") val uploadType: String? = null,
    @SerializedName("file") val file: FileDto? = null,
    @SerializedName("resumable") val resumable: ResumableDto? = null,
)

internal data class FileListResponseDto(
    @SerializedName("files") val files: List<FileDto>? = null,
    @SerializedName("next_page_token") val nextPageToken: String? = null,
)

internal data class AboutQuotaDto(
    @SerializedName("limit") val limit: String? = null,
    @SerializedName("usage") val usage: String? = null,
)

internal data class AboutResponseDto(
    @SerializedName("quota") val quota: AboutQuotaDto? = null,
)
