package su.afk.kemonos.creatorPost.presenter.delegates

import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.creatorPost.presenter.CreatorPostState.Effect
import su.afk.kemonos.creatorPost.presenter.CreatorPostState.State
import su.afk.kemonos.creatorPost.presenter.helper.collectDownloadAllItems
import su.afk.kemonos.domain.slug
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.pikpak.api.model.PikPakFileRequest
import su.afk.kemonos.pikpak.api.model.PikPakPostRequest
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.preferences.domainResolver.selectedSiteByService
import javax.inject.Inject

internal class PostDownloadDelegate @Inject constructor(
    private val downloadUtil: IDownloadUtil,
    private val domainResolver: IDomainResolver,
    private val pikPakEnqueuer: IPikPakTransferEnqueuer,
) {

    /** Подключён ли PikPak: по нему экран решает, показывать ли действие переноса. */
    val pikPakReady: Flow<Boolean> = pikPakEnqueuer.isReady

    /** Постановка одной загрузки в системный DownloadManager + тост-эффект */
    suspend fun download(
        url: String,
        fileName: String?,
        state: State,
        sendEffect: (Effect) -> Unit,
        fileIndex: Int = 1,
    ) {
        val post = state.post?.post

        downloadUtil.enqueueSystemDownload(
            url = url,
            fileName = fileName,
            service = state.service,
            creatorName = state.profile?.name,
            postId = state.postId,
            postTitle = post?.title,
            /**
             * Пост открыт сам по себе: его места в ленте автора экран не знает,
             * поэтому порядковый номер остаётся нулевым.
             */
            postPublished = post?.published ?: post?.added,
            fileIndex = fileIndex,
        )
        sendEffect(Effect.DownloadToast(fileName.orEmpty()))
    }

    /**
     * Массовая загрузка всех доступных вложений/медиа поста.
     *
     * По умолчанию файлы уходят в PikPak: оставить их только на устройстве —
     * отдельный выбор «local only» в настройках переноса. Если фича не
     * настроена, остаётся обычный DownloadManager.
     */
    suspend fun downloadAll(
        state: State,
        sendEffect: (Effect) -> Unit,
    ) {
        if (pikPakEnqueuer.shouldUpload()) {
            sendToPikPak(state, sendEffect)
            return
        }

        /**
         * Пачкой, а не поштучно: десятки вложений разом — это и есть поток, о
         * котором просил держатель файловых серверов. Файлы ждут места в
         * списке загрузок и уходят загрузчику по пять, не чаще раза в секунду.
         */
        val post = state.post?.post
        itemsOf(state).forEachIndexed { index, item ->
            downloadUtil.enqueueWhenAllowed(
                url = item.url,
                fileName = item.fileName,
                service = state.service,
                creatorName = state.profile?.name,
                postId = state.postId,
                postTitle = post?.title,
                postPublished = post?.published ?: post?.added,
                fileIndex = index + 1,
            )
            sendEffect(Effect.DownloadToast(item.fileName.orEmpty()))
        }
    }

    /**
     * Перенос поста в PikPak: те же файлы, что и у «скачать всё».
     *
     * Список собирается здесь, а не в фиче PikPak: правила сборки ссылок знает
     * экран поста, и дублировать их во второй раз незачем.
     */
    suspend fun sendToPikPak(
        state: State,
        sendEffect: (Effect) -> Unit,
    ) {
        val post = state.post ?: return
        val items = itemsOf(state)
        if (items.isEmpty()) return

        val result = pikPakEnqueuer.enqueuePost(
            PikPakPostRequest(
                siteSlug = domainResolver.selectedSiteByService(state.service).slug,
                service = state.service,
                creatorName = state.profile?.name,
                postId = state.postId,
                postTitle = post.post.title,
                postPublished = post.post.published ?: post.post.added,
                postText = post.post.content,
                files = items.map { PikPakFileRequest(url = it.url, fileName = it.fileName) },
            )
        )
        sendEffect(Effect.PikPakEnqueued(result.enqueued))
    }

    private suspend fun itemsOf(state: State) =
        state.post?.collectDownloadAllItems(
            fallbackBaseUrl = domainResolver.fileBaseUrlByService(state.service),
            mediaUrlScheme = domainResolver.mediaUrlSchemeByService(state.service),
        ).orEmpty()
}
