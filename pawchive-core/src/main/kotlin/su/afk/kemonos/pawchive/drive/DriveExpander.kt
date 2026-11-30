package su.afk.kemonos.pawchive.drive

/**
 * Файл из ссылки Drive, который нужно скачать.
 *
 * @param path путь внутри папки поста: имя файла, а у содержимого папки —
 * `Папка/Вложенная/имя.ext`.
 */
data class DriveFileJob(
    val uri: DriveUri,
    val path: String,
)

/** Во что развернулась одна ссылка. */
sealed interface DriveExpansion {
    /** @param truncated папка больше предела: взяли первые [DriveExpander.MAX_FILES] файлов. */
    data class Files(val jobs: List<DriveFileJob>, val truncated: Boolean = false, val limited: Int = 0) : DriveExpansion

    data object NeedsAccount : DriveExpansion
    data object Gone : DriveExpansion
    data object NoAccess : DriveExpansion
    data object NeedsConfirm : DriveExpansion
    data class Unavailable(val why: String) : DriveExpansion
    data class Busy(val code: Int) : DriveExpansion
    data class Failed(val note: String) : DriveExpansion
}

/**
 * Разворачивает ссылку Drive в список файлов: папку — со всеми вложенными,
 * с теми же именами и раскладкой, что в Drive.
 *
 * Без учётной записи — публичные страницы ([DriveWeb]); с учётной записью —
 * Drive API ([DriveApi]) с её токеном. Одноимённые файлы в одной папке
 * получают « (2)», « (3)»: иначе при переносе один затёр бы или выбросил другой.
 */
class DriveExpander(
    private val web: DriveWeb,
    private val api: DriveApi,
    private val tokens: DriveTokenSource?,
) {

    suspend fun expand(ref: DriveRef, account: String?): DriveExpansion =
        if (account == null) expandPublic(ref) else expandWith(ref, account)

    private suspend fun expandPublic(ref: DriveRef): DriveExpansion = when (ref) {
        is DriveRef.File -> publicFile(ref)
        is DriveRef.Doc -> when (val probe = web.probeDoc(ref)) {
            is DriveAnswer.Ok -> DriveExpansion.Files(listOf(DriveFileJob(DriveUri(ref), docName(probe.value.name, ref))))
            else -> failure(probe)
        }
        is DriveRef.Folder -> publicFolder(ref)
        is DriveRef.Either -> when (val asFile = publicFile(DriveRef.File(ref.id, ref.resourceKey))) {
            /** `open?id=` папки: файл по нему не отдают — пробуем как папку. */
            is DriveExpansion.Gone, is DriveExpansion.Failed -> publicFolder(DriveRef.Folder(ref.id, ref.resourceKey))
            else -> asFile
        }
    }

    private suspend fun publicFile(file: DriveRef.File): DriveExpansion = when (val probe = web.probeFile(file)) {
        is DriveAnswer.Ok -> {
            val name = (probe.value.name ?: web.nameFromPage(file) ?: file.id).replace('/', '_')
            DriveExpansion.Files(listOf(DriveFileJob(DriveUri(file), name)))
        }
        /**
         * Лимит скачиваний: файл есть, но сейчас его не дают. Ставим всё равно —
         * под именем со страницы просмотра: в списке загрузок он будет с
         * причиной и кнопкой «повторить», когда лимит сбросится.
         */
        is DriveAnswer.Limited -> DriveExpansion.Files(
            listOf(DriveFileJob(DriveUri(file), (web.nameFromPage(file) ?: file.id).replace('/', '_'))),
            limited = 1,
        )
        else -> failure(probe)
    }

    private suspend fun publicFolder(root: DriveRef.Folder): DriveExpansion {
        val first = when (val page = web.listFolder(root)) {
            is DriveAnswer.Ok -> page.value
            else -> return failure(page)
        }
        val walk = Walk()
        /** «/» в имени папки — не вложенная папка. */
        val rootName = (first.title?.takeIf { it.isNotBlank() } ?: root.id).replace('/', '_')
        val queue = ArrayDeque<Triple<DriveFolderPage, String, Int>>()
        queue += Triple(first, rootName, 0)
        while (queue.isNotEmpty() && !walk.full) {
            val (page, path, depth) = queue.removeFirst()
            val names = walk.namesIn(path)
            for (entry in page.entries) {
                if (walk.full) break
                when (val ref = entry.ref) {
                    is DriveRef.File, is DriveRef.Either -> walk.add(
                        DriveFileJob(DriveUri(DriveRef.File(ref.id, ref.resourceKey)), "$path/" + names.unique(entry.name)),
                    )
                    is DriveRef.Doc -> walk.add(DriveFileJob(DriveUri(ref), "$path/" + names.unique(docName(entry.name, ref))))
                    is DriveRef.Folder -> {
                        if (depth + 1 > MAX_DEPTH || !walk.visit(ref.id)) continue
                        val sub = names.unique(entry.name.ifBlank { ref.id })
                        when (val inner = web.listFolder(ref)) {
                            is DriveAnswer.Ok -> queue += Triple(inner.value, "$path/$sub", depth + 1)
                            /** Вложенная папка закрыта или удалена: остальное всё равно качаем. */
                            else -> walk.skippedFolders++
                        }
                    }
                }
            }
        }
        return DriveExpansion.Files(walk.jobs, truncated = walk.full)
    }

    private suspend fun expandWith(ref: DriveRef, account: String): DriveExpansion {
        val source = tokens ?: return DriveExpansion.Unavailable("no token source")
        var renewed = false
        while (true) {
            val token = when (val t = source.token(account)) {
                is DriveToken.Ready -> t.value
                DriveToken.NeedsConfirm -> return DriveExpansion.NeedsConfirm
                DriveToken.NotOnDevice -> return DriveExpansion.NoAccess
                is DriveToken.Unavailable -> return DriveExpansion.Unavailable(t.why)
            }
            val outcome = expandApi(ref, account, token)
            if (outcome !is ApiOutcome.Expired) return (outcome as ApiOutcome.Done).expansion
            if (renewed) return DriveExpansion.Failed("token refused twice")
            source.invalidate(token)
            renewed = true
        }
    }

    private sealed interface ApiOutcome {
        data class Done(val expansion: DriveExpansion) : ApiOutcome
        data object Expired : ApiOutcome
    }

    private suspend fun expandApi(ref: DriveRef, account: String, token: String): ApiOutcome {
        val top = when (val answer = api.file(ref, token)) {
            is DriveAnswer.Ok -> answer.value
            DriveAnswer.TokenExpired -> return ApiOutcome.Expired
            else -> return ApiOutcome.Done(failure(answer))
        }
        val item = resolveShortcut(top, token) ?: return ApiOutcome.Done(DriveExpansion.Gone)
        if (!item.isFolder) {
            val job = jobFor(item, account, item.name.ifBlank { item.id }) ?: return ApiOutcome.Done(DriveExpansion.Failed("not downloadable"))
            return ApiOutcome.Done(DriveExpansion.Files(listOf(job)))
        }
        val walk = Walk()
        val queue = ArrayDeque<Triple<ApiFile, String, Int>>()
        queue += Triple(item, item.name.ifBlank { item.id }.replace('/', '_'), 0)
        walk.visit(item.id)
        while (queue.isNotEmpty() && !walk.full) {
            val (folder, path, depth) = queue.removeFirst()
            val children = when (val answer = api.children(DriveRef.Folder(folder.id, folder.resourceKey), token)) {
                is DriveAnswer.Ok -> answer.value
                DriveAnswer.TokenExpired -> return ApiOutcome.Expired
                else -> {
                    walk.skippedFolders++
                    continue
                }
            }
            val names = walk.namesIn(path)
            for (child in children.sortedBy { it.name.lowercase() }) {
                if (walk.full) break
                val entry = resolveShortcut(child, token) ?: continue
                if (entry.isFolder) {
                    if (depth + 1 > MAX_DEPTH || !walk.visit(entry.id)) continue
                    queue += Triple(entry, "$path/" + names.unique(entry.name.ifBlank { entry.id }), depth + 1)
                } else {
                    val job = jobFor(entry, account, "") ?: continue
                    walk.add(job.copy(path = "$path/" + names.unique(job.path)))
                }
            }
        }
        return ApiOutcome.Done(DriveExpansion.Files(walk.jobs, truncated = walk.full))
    }

    /** Ярлык — на то, на что он указывает; null — цель недоступна. */
    private suspend fun resolveShortcut(item: ApiFile, token: String): ApiFile? {
        if (item.mimeType != ApiFile.SHORTCUT_MIME) return item
        val targetId = item.shortcutDetails?.targetId ?: return null
        val ref = DriveRef.File(targetId, item.shortcutDetails.targetResourceKey)
        val target = (api.file(ref, token) as? DriveAnswer.Ok)?.value ?: return null
        /** Имя — как у ярлыка: под ним его видит владелец папки. */
        return if (item.name.isNotBlank()) target.copy(name = item.name) else target
    }

    /** @param name имя для одиночной ссылки; пустое — имя самого файла. */
    private fun jobFor(item: ApiFile, account: String, name: String): DriveFileJob? {
        val base = name.ifBlank { item.name.ifBlank { item.id } }.replace('/', '_')
        DocType.ofGoogleMime(item.mimeType)?.let { type ->
            val doc = DriveRef.Doc(type, item.id, item.resourceKey)
            return DriveFileJob(DriveUri(doc, account), docName(base, doc))
        }
        /** Формы, сайты и прочее Google, что не выгружается в файл. */
        if (item.mimeType.startsWith("application/vnd.google-apps.")) return null
        return DriveFileJob(DriveUri(DriveRef.File(item.id, item.resourceKey), account), base)
    }

    private fun failure(answer: DriveAnswer<*>): DriveExpansion = when (answer) {
        is DriveAnswer.Ok<*> -> DriveExpansion.Failed("unexpected")
        DriveAnswer.NeedsAccount -> DriveExpansion.NeedsAccount
        DriveAnswer.Gone -> DriveExpansion.Gone
        DriveAnswer.NoAccess -> DriveExpansion.NoAccess
        DriveAnswer.TokenExpired -> DriveExpansion.Failed("token expired")
        DriveAnswer.Limited -> DriveExpansion.Failed("limit")
        is DriveAnswer.Busy -> DriveExpansion.Busy(answer.code)
        is DriveAnswer.Failed -> DriveExpansion.Failed(answer.note.ifBlank { "HTTP ${answer.code}" })
    }

    /** Обход одной ссылки: пределы и занятые имена в каждой папке. */
    private class Walk {
        val jobs = mutableListOf<DriveFileJob>()
        private val seenFolders = HashSet<String>()
        private val namesByFolder = HashMap<String, UniqueNames>()
        var skippedFolders = 0
        val full: Boolean get() = jobs.size >= MAX_FILES || seenFolders.size >= MAX_FOLDERS

        fun add(job: DriveFileJob) {
            if (!full) jobs += job
        }

        /** false — папку уже обходили (кольцо из ярлыков) или папок слишком много. */
        fun visit(id: String): Boolean = seenFolders.size < MAX_FOLDERS && seenFolders.add(id)

        fun namesIn(path: String): UniqueNames = namesByFolder.getOrPut(path) { UniqueNames() }
    }

    companion object {
        const val MAX_FILES = 5_000
        const val MAX_FOLDERS = 1_000
        const val MAX_DEPTH = 12

        /** Имя выгрузки документа: своё расширение, если его ещё нет. */
        fun docName(name: String?, doc: DriveRef.Doc): String {
            val base = (name?.trim()?.takeIf { it.isNotEmpty() } ?: doc.id).replace('/', '_')
            return if (base.endsWith(".${doc.type.extension}", ignoreCase = true)) base else "$base.${doc.type.extension}"
        }
    }
}

/** Имена в одной папке без повторов: «a.png», «a (2).png», без учёта регистра. */
class UniqueNames {
    private val taken = HashSet<String>()

    fun unique(name: String): String {
        val clean = name.replace('/', '_').trim().ifEmpty { "file" }
        if (taken.add(clean.lowercase())) return clean
        val dot = clean.lastIndexOf('.').takeIf { it > 0 } ?: clean.length
        val stem = clean.substring(0, dot)
        val ext = clean.substring(dot)
        var n = 2
        while (true) {
            val candidate = "$stem ($n)$ext"
            if (taken.add(candidate.lowercase())) return candidate
            n++
        }
    }
}
