package su.afk.kemonos.pikpak.data.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import su.afk.kemonos.pikpak.data.dto.drive.AboutResponseDto
import su.afk.kemonos.pikpak.data.dto.drive.CreateFileRequestDto
import su.afk.kemonos.pikpak.data.dto.drive.CreateFileResponseDto
import su.afk.kemonos.pikpak.data.dto.drive.CreateFolderRequestDto
import su.afk.kemonos.pikpak.data.dto.drive.BatchIdsRequestDto
import su.afk.kemonos.pikpak.data.dto.drive.FileDetailDto
import su.afk.kemonos.pikpak.data.dto.drive.FileListResponseDto

/** api-drive.mypikpak.com — файлы и папки. */
internal interface PikPakDriveApi {

    @GET("drive/v1/about")
    suspend fun about(): Response<AboutResponseDto>

    @POST("drive/v1/files")
    suspend fun createFolder(
        @Body body: CreateFolderRequestDto,
    ): Response<CreateFileResponseDto>

    @POST("drive/v1/files")
    suspend fun createFile(
        @Body body: CreateFileRequestDto,
    ): Response<CreateFileResponseDto>

    /**
     * Содержимое папки страницами.
     *
     * Серверный фильтр по имени намеренно не используется: его синтаксис не
     * документирован, а неудачный запрос неотличим от «ничего не нашлось» —
     * и тогда клиент пытается создать уже существующую папку, получая 400.
     */
    /** Убрать в корзину: незавершённая запись занимает имя, но файлом не является. */
    @POST("drive/v1/files:batchTrash")
    suspend fun batchTrash(
        @Body body: BatchIdsRequestDto,
    ): Response<Unit>

    /** Один файл со ссылкой на скачивание: в списке папки её не отдают. */
    @GET("drive/v1/files/{id}")
    suspend fun file(
        @Path("id") id: String,
    ): Response<FileDetailDto>

    @GET("drive/v1/files")
    suspend fun listFiles(
        /** null — корень диска: пустой `parent_id=` сервер отклоняет. */
        @Query("parent_id") parentId: String?,
        @Query("limit") limit: Int = PAGE_LIMIT,
        @Query("page_token") pageToken: String? = null,
    ): Response<FileListResponseDto>
}

private const val PAGE_LIMIT = 100
