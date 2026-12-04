package su.afk.kemonos.vault.store

import su.afk.kemonos.vault.crypto.VaultPack
import su.afk.kemonos.vault.drive.DriveHttpException

/**
 * What a deletion came to. [left]: folders that are still on Drive, because
 * Drive refused them (and, for a folder, something in it); everything else
 * went. [refusal]: Drive's first "no", for the reason shown.
 */
data class TrashResult(
    val left: List<VNode> = emptyList(),
    val refusal: DriveHttpException? = null,
    /** Files that went to the trash (or out of their pack) when some were [left]. */
    val moved: Int = 0,
) {
    val complete: Boolean get() = left.isEmpty()
}

/**
 * Moves a folder of [tree] to the Drive trash, and when Drive refuses it whole,
 * the pieces it will take.
 *
 * One request for the folder is the usual case: Drive takes everything in it
 * along. Drive can refuse that for something inside, not for the folder
 * itself: an item this app may not change (`drive.file` covers only what the
 * app made or opened; a file put in through Drive's own site or another app
 * is not visible here and cannot be moved by it), or a folder with very many
 * items it gives up on. Then each folder inside is tried the same way and the
 * files one by one (the members of a pack together), and the folder again
 * once all of it went. Whatever Drive still refuses stays, so the person sees
 * it remains, with the reason ([TrashResult]).
 *
 * A failure that is not about one item (no network, the account's sign-in,
 * a limit of the day) stops it all at once: retrying every piece would only
 * fail the same way.
 *
 * @param trashItem one Drive item (a folder with what is in it, or a file) to the trash
 * @param trashMembers members of one pack (by index), deleted from it
 * @param forget the tree without an item that went (and what was in it)
 */
internal class TreeTrash(
    private val tree: VaultTree,
    private val trashItem: suspend (String) -> Unit,
    private val trashMembers: suspend (packId: String, indices: Set<Int>) -> Unit,
    private val forget: suspend (String) -> Unit,
) {
    private val left = ArrayList<VNode>()
    private var refusal: DriveHttpException? = null
    private var moved = 0

    suspend fun run(folder: VNode): TrashResult {
        val whole = folder(folder)
        return if (whole) TrashResult() else TrashResult(left.toList(), refusal, moved)
    }

    /** true when [node] and everything in it went. */
    private suspend fun folder(node: VNode): Boolean {
        val first = attempt(node.id) ?: return gone(node)
        if (!splitsFolder(first)) throw first
        note(first)
        var all = true
        val children = tree.childrenOf(node.id)
        for (child in children.filter { it.folder }) {
            if (!folder(child)) all = false
        }
        val files = children.filterNot { it.folder }
        for (file in files.filter { VaultPack.splitId(it.id) == null }) {
            val failure = attempt(file.id)
            if (failure == null) {
                gone(file)
            } else {
                if (!splitsFile(failure)) throw failure
                note(failure)
                all = false
            }
        }
        files.mapNotNull { VaultPack.splitId(it.id) }
            .groupBy({ it.first }, { it.second })
            .forEach { (packId, indices) ->
                try {
                    trashMembers(packId, indices.toSet())
                    moved += indices.size
                } catch (failure: DriveHttpException) {
                    if (failure.code == NOT_FOUND) {
                        indices.forEach { forget(VaultPack.memberId(packId, it)) }
                        moved += indices.size
                        return@forEach
                    }
                    if (!splitsFile(failure)) throw failure
                    note(failure)
                    all = false
                }
            }
        if (!all) {
            left += node
            return false
        }
        /** Everything in it went: the folder alone, empty now. */
        val again = attempt(node.id) ?: return gone(node)
        if (!splitsFolder(again)) throw again
        note(again)
        left += node
        return false
    }

    /** null when [id] went to the trash (or was gone already); otherwise Drive's answer. */
    private suspend fun attempt(id: String): DriveHttpException? = try {
        trashItem(id)
        null
    } catch (failure: DriveHttpException) {
        if (failure.code == NOT_FOUND) null else failure
    }

    private suspend fun gone(node: VNode): Boolean {
        moved += if (node.folder) tree.filesUnder(node.id).size else 1
        forget(node.id)
        return true
    }

    private fun note(failure: DriveHttpException) {
        if (refusal == null || refusal?.code == 0) refusal = failure
    }

    companion object {
        private const val NOT_FOUND = 404

        /** Not about this one item: every other request would fail the same way. */
        private fun general(failure: DriveHttpException) = failure.rateLimited || failure.dailyLimit || failure.code == 401

        /**
         * A folder refused (or not answered in time, after the retries): its
         * pieces may still go. No answer at all is tried in pieces too, since
         * a folder with a great deal in it can take Drive longer than the wait;
         * the first file that gets no answer shows whether the network is down.
         */
        fun splitsFolder(failure: DriveHttpException): Boolean = !general(failure)

        /** A file refused: the others go on. No answer for a file means no network: all stops. */
        fun splitsFile(failure: DriveHttpException): Boolean = failure.code != 0 && !general(failure)
    }
}
