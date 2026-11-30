package su.afk.kemonos.creatorProfile.domain.useCase

import kotlinx.coroutines.flow.first
import su.afk.kemonos.creatorProfile.domain.repository.ICreatorsRepository
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.domain.slug
import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.pikpak.api.BulkDownloadPhase
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import su.afk.kemonos.pikpak.api.IPikPakTransferEnqueuer
import su.afk.kemonos.pikpak.api.model.PikPakFileRequest
import su.afk.kemonos.pikpak.api.model.PikPakPostRequest
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.preferences.domainResolver.selectedSiteByService
import su.afk.kemonos.utils.url.buildContentUrl
import javax.inject.Inject
import su.afk.kemonos.storage.api.repository.download.IDeadSourceFilesRepository

/** Сколько всего собрали по автору. */
internal data class BulkDownloadResult(
    val posts: Int,
    val files: Int,

    /** Файлы ушли в PikPak, а не только в «Загрузки». */
    val uploaded: Boolean,

    /** Верхний пост ленты на момент обхода: по нему видно, что автор обновился. */
    val newestPostId: String?,
)

/**
 * Скачивание всех постов автора одной командой.
 *
 * Посты берутся страницами списка, а не открываются по одному: список уже
 * содержит и `file`, и `attachments`, поэтому лишний запрос на каждый пост
 * ничего бы не добавил, а для автора с сотнями постов стоил бы сотен обращений.
 *
 * Куда уедут файлы, решает [IPikPakTransferEnqueuer.shouldUpload]: по умолчанию
 * в облако, и только «local only» в настройках оставляет их на устройстве.
 */
internal class DownloadCreatorPostsUseCase @Inject constructor(
    private val repository: ICreatorsRepository,
    private val domainResolver: IDomainResolver,
    private val downloadUtil: IDownloadUtil,
    private val pikPakEnqueuer: IPikPakTransferEnqueuer,
    private val progress: IBulkDownloadProgress,
    private val deadFiles: IDeadSourceFilesRepository,
) {

    /**
     * @param tags брать только посты с этими метками. Пусто — весь автор.
     */
    suspend operator fun invoke(
        service: String,
        creatorId: String,
        creatorName: String?,
        tags: List<String> = emptyList(),
    ): BulkDownloadResult {
        /**
         * Лента крупного автора читается страницами и не за секунду; полоса на
         * это время остаётся на экране, просто без деления.
         */
        progress.begin(creatorName.orEmpty(), BulkDownloadPhase.READING_FEED)

        val posts = allPosts(service = service, creatorId = creatorId)

        val upload = pikPakEnqueuer.shouldUpload()

        val fallbackBaseUrl = domainResolver.fileBaseUrlByService(service)
        val scheme = domainResolver.mediaUrlSchemeByService(service)
        val siteSlug = domainResolver.selectedSiteByService(service).slug

        /**
         * Лента приходит от нового к старому, а нумеруем от старого: иначе
         * каждый новый пост сдвигал бы номера всего, что уже скачано.
         *
         * Посты без файлов отсеиваются здесь, до запуска полосы: воркера под них
         * не будет, и в общем числе они навсегда остались бы незавершёнными.
         */
        val oldestFirst = posts.asReversed()

        val queued = oldestFirst
            .mapIndexed { postIndex, post ->
                postIndex to post.downloadItems(
                    fallbackBaseUrl = fallbackBaseUrl,
                    scheme = scheme,
                )
            }
            .filter { (_, items) -> items.isNotEmpty() }
            /**
             * Отбор по меткам — после нумерации, а не вместо обхода.
             *
             * Номер поста в имени файла — это его место в полной ленте автора.
             * Считать его по отобранной части значило бы назвать один и тот же
             * пост по-разному в зависимости от того, как до него дошли, и
             * проверка «уже в облаке» перестала бы его узнавать.
             */
            .filter { (postIndex, _) -> oldestFirst[postIndex].hasAnyTag(tags) }

        progress.start(
            creatorName = creatorName.orEmpty(),
            totalFiles = queued.sumOf { (_, items) -> items.size },
        )

        var files = 0

        /**
         * Сколько постов автора не пришлось трогать.
         *
         * По ним и видно, что ещё не выгружено: остальное — либо уже в облаке,
         * либо потеряно источником, и в обоих случаях работы с ним нет.
         */
        var settled = 0
        var pending = 0

        /** Сколько ссылок не стали запрашивать: источник их уже терял. */
        var skippedDead = 0

        for ((postIndex, items) in queued) {
            val post = posts.asReversed()[postIndex]
            files += items.size

            if (!upload) {
                /**
                 * Файлы, которых у источника уже нет, не запрашиваются.
                 *
                 * Старый пост теряет вложения насовсем: на такую ссылку
                 * сервер отвечает «нет» и будет отвечать всегда. Раз это уже
                 * видели — второй раз не спрашиваем: по секунде на ссылку, и
                 * у одного автора их набирались десятки подряд.
                 */
                val dead = runCatching { deadFiles.deadAmong(items.map { it.url }) }
                    .getOrDefault(emptySet())

                val alive = items.filterIndexed { _, item -> item.url !in dead }

                if (alive.isEmpty()) {
                    skippedDead += items.size
                    progress.advance(items.size)
                    continue
                }

                items.forEachIndexed { fileIndex, item ->
                    /** Номер файла считается по посту, а не по уцелевшим. */
                    if (item.url in dead) {
                        skippedDead++
                        progress.advance(1)
                        return@forEachIndexed
                    }

                    /**
                     * По одному, с паузой и с оглядкой на то, сколько система
                     * уже качает. Раньше весь автор уходил в системную очередь
                     * разом — пять сотен файлов за восемь секунд, — и источник
                     * отвечал ошибкой на большую их часть.
                     */
                    downloadUtil.awaitDownloadSlot()

                    downloadUtil.enqueueSystemDownload(
                        url = item.url,
                        fileName = item.fileName,
                        service = service,
                        creatorName = creatorName,
                        postId = post.id,
                        postTitle = post.title,
                        postIndex = postIndex + 1,
                        postPublished = post.published ?: post.added,
                        fileIndex = fileIndex + 1,
                    )

                    /**
                     * Полоса двигается здесь же.
                     *
                     * На локальном пути её не двигал никто: цикл проскакивал
                     * счётчик и сразу снимал полосу. Она показывала ноль
                     * процентов ровно столько, сколько шла раздача заданий, и
                     * исчезала до того, как скачался первый файл.
                     */
                    progress.advance(1)
                }
                continue
            }

            /**
             * Пост, который не удалось поставить, не должен обрывать обход.
             *
             * Один такой уже стоил половины автора: задание не влезло в
             * ограничения WorkManager, исключение вышло наружу, и лента
             * дальше не читалась вовсе.
             */
            val result = runCatching {
                pikPakEnqueuer.enqueuePost(
                    PikPakPostRequest(
                        siteSlug = siteSlug,
                        service = service,
                        creatorName = creatorName,
                        postId = post.id,
                        postTitle = post.title,
                        postIndex = postIndex + 1,
                        postPublished = post.published ?: post.added,
                        /** Пароль к архиву авторы пишут в теле поста. */
                        postText = post.content ?: post.substring,
                        files = items.map { PikPakFileRequest(url = it.url, fileName = it.fileName) },
                    )
                )
            }.onFailure { error ->
                android.util.Log.w("KemonosBulk", "post ${post.id} not queued", error)

                /** Воркера под него не будет: иначе полоса никогда не дойдёт до конца. */
                progress.advance(items.size)
            }

            /**
             * Пост, уже лежащий в облаке, воркера не получает: полосу за него
             * двигаем сами.
             */
            if (result.getOrNull()?.enqueued == 0) {
                settled++
                progress.advance(items.size)
            } else {
                pending++

                /**
                 * Ждём только после того, как пост стал работой.
                 *
                 * Раньше ожидание стояло перед проверкой и придерживало обход
                 * целиком — включая посты, которые никакой работы не создают.
                 * Автор, у которого полторы тысячи постов уже выгружены,
                 * замирал на первом же из них, пока не разберут очередь
                 * воркеров: пропуск, ради которого всё и делалось, не успевал
                 * случиться ни разу. Пропуск воркера не заводит, ждать под
                 * него нечего.
                 */
                awaitCapacity()
            }
        }

        /**
         * Итог по автору — чтобы не пересчитывать его по строчкам лога.
         *
         * Доля считается от постов с файлами: пустые посты работой не были
         * никогда и в знаменателе только мешают.
         */
        if (upload) {
            val done = if (queued.isEmpty()) 100 else settled * PERCENT / queued.size
            android.util.Log.i(
                "KemonosBulk",
                "creator report '${creatorName.orEmpty()}': posts=${queued.size} " +
                    "settled=$settled pending=$pending done=$done%",
            )
        } else {
            /**
             * Локальный путь не говорил о себе ничего.
             *
             * Системный загрузчик молчит, и автор, у которого источник потерял
             * все файлы, выглядел точно так же, как удавшийся: полоса прошла,
             * папка пуста, в логе ни строчки.
             */
            android.util.Log.i(
                "KemonosBulk",
                "creator report '${creatorName.orEmpty()}': posts=${queued.size} " +
                    "files=$files skipped=$skippedDead (source lost them)",
            )
        }

        /**
         * Локальный путь завершается здесь же: системный загрузчик не сообщает о
         * готовности поста, и полоса иначе висела бы до перезапуска.
         */
        if (!upload) progress.finish()

        return BulkDownloadResult(
            posts = posts.size,
            files = files,
            uploaded = upload,
            newestPostId = posts.firstOrNull()?.id,
        )
    }

    /**
     * Придерживает обход, пока в работе слишком много постов.
     *
     * Считает сам WorkManager: сколько работ подготовки ещё не завершилось.
     * Раньше это выводилось из полосы прогресса — «поставлено минус готово», —
     * и стоило полосе дойти до конца раньше времени, как обход переставал
     * придерживаться вовсе и вываливал остаток разом.
     */
    private suspend fun awaitCapacity() {
        val preparing = pikPakEnqueuer.observePreparingCount()

        if (preparing.first() < MAX_IN_FLIGHT_POSTS) return
        preparing.first { it <= RESUME_IN_FLIGHT_POSTS }
    }

    /**
     * Все посты автора постранично.
     *
     * Ограничение [MAX_PAGES] — предохранитель от бесконечного цикла, если
     * источник вдруг перестанет уменьшать выдачу на последней странице.
     */
    private suspend fun allPosts(service: String, creatorId: String): List<PostDomain> {
        val collected = mutableListOf<PostDomain>()
        val seen = mutableSetOf<String>()

        var offset = 0
        var page = 0

        while (page < MAX_PAGES) {
            val chunk = repository.getProfilePosts(
                service = service,
                id = creatorId,
                search = null,
                tag = null,
                offset = offset,
            )

            if (chunk.isEmpty()) break

            /** Страницы источников иногда перекрываются: один пост дважды качать не надо. */
            chunk.filter { seen.add(it.id) }.forEach(collected::add)

            if (chunk.size < PAGE_SIZE) break

            offset += PAGE_SIZE
            page++
        }

        return collected
    }

    /** Без меток берём всё; иначе хватает одной совпавшей. */
    private fun PostDomain.hasAnyTag(tags: List<String>): Boolean {
        if (tags.isEmpty()) return true

        val own = this.tags.map { it.trim().lowercase() }.toSet()
        return tags.any { it.trim().lowercase() in own }
    }

    private fun PostDomain.downloadItems(
        fallbackBaseUrl: String,
        scheme: su.afk.kemonos.domain.MediaUrlScheme,
    ): List<BulkDownloadItem> {
        val attachments = buildList {
            /**
             * `file` — та же картинка, что и первое вложение, но у части
             * источников её нет в `attachments`. Дубли снимаются ниже по ссылке.
             */
            file?.let { add(AttachmentDomain(server = null, path = it.path, name = it.name)) }
            addAll(this@downloadItems.attachments)
        }

        return attachments.asSequence()
            .filter { it.path.isNotBlank() }
            .map {
                BulkDownloadItem(
                    url = it.buildContentUrl(scheme = scheme, fallbackBaseUrl = fallbackBaseUrl),
                    fileName = it.name,
                )
            }
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url.substringBefore('?') }
            .toList()
    }

    private data class BulkDownloadItem(
        val url: String,
        val fileName: String?,
    )

    private companion object {
        /** Совпадает с размером страницы ленты автора. */
        const val PAGE_SIZE = 50
        const val MAX_PAGES = 200
        const val PERCENT = 100


        /**
         * Сколько постов готовится одновременно.
         *
         * Двое, и это арифметика, а не осторожность. Файлы у источника берутся
         * по одному в секунду на всё приложение, и посты этот темп делят: при
         * дюжине сразу каждому достаётся файл в двенадцать секунд. Пост из
         * двухсот пятидесяти файлов — а такие у авторов есть — собирался бы
         * почти час, тогда как фоновой работе WorkManager отводит около десяти
         * минут. Дальше воркера снимают, и он теряет всё скачанное: черновики
         * поста удаляются вместе с ним. Следующий заход начинает с нуля и
         * упирается в тот же предел — большой пост не мог завершиться никогда.
         *
         * При двух самый большой пост укладывается в отведённое время с
         * запасом. Общая скорость от этого не падает: её задаёт тот же один
         * запрос в секунду, сколько постов его ни дели.
         *
         * Число ограничивает и сами работы WorkManager, а не только выдачу:
         * после перезапуска процесса система возвращает к жизни разом все
         * незавершённые, мимо всякой выдачи. Больше двух их теперь не бывает.
         */
        const val MAX_IN_FLIGHT_POSTS = 2
        const val RESUME_IN_FLIGHT_POSTS = 1
    }
}
