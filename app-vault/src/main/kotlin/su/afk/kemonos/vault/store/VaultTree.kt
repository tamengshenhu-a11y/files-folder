package su.afk.kemonos.vault.store

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

/**
 * One file or folder in the vault, with its real name (decrypted).
 *
 * @param id Drive file id.
 * @param parent Drive id of the folder it is in; the vault folder for the top level.
 * @param size plain bytes (files); folders -1.
 * @param modified when it was downloaded or unpacked (ms).
 */
@Serializable
data class VNode(
    val id: String,
    val parent: String,
    val name: String,
    val folder: Boolean,
    val size: Long = -1,
    val modified: Long = 0,
)

/**
 * The vault as a tree of names, read from Drive and kept on the phone
 * (sealed with the vault key, [VaultIndex]) so the lists open at once.
 *
 * Immutable: every change makes a new tree, so a screen holding one never
 * sees it change under it.
 */
class VaultTree private constructor(
    val rootId: String,
    private val byId: Map<String, VNode>,
    private val children: Map<String, List<String>>,
) {
    val size: Int get() = byId.size

    fun node(id: String): VNode? = byId[id]

    fun childrenOf(folderId: String): List<VNode> = children[folderId].orEmpty().mapNotNull { byId[it] }

    /** How many items [folderId] holds (without making the list). */
    fun countIn(folderId: String): Int = children[folderId]?.size ?: 0

    /** The names in one folder, made the first time it is looked in (every picture of a list looks up its path). */
    private class Names(val any: Map<String, VNode>, val folders: Map<String, VNode>)

    private val names = ConcurrentHashMap<String, Names>()

    private fun namesIn(folderId: String): Names = names.getOrPut(folderId) {
        val any = HashMap<String, VNode>()
        val folders = HashMap<String, VNode>()
        /** The first of a name wins, as a walk through the list would find it. */
        childrenOf(folderId).forEach { node ->
            any.putIfAbsent(node.name, node)
            if (node.folder) folders.putIfAbsent(node.name, node)
        }
        Names(any, folders)
    }

    fun childNamed(folderId: String, name: String): VNode? = namesIn(folderId).any[name]

    /** The folder [name] in [folderId]. */
    fun folderNamed(folderId: String, name: String): VNode? = namesIn(folderId).folders[name]

    /** Folder id for path segments below the vault folder; [rootId] for none, null if missing. */
    fun folderAt(path: List<String>): String? {
        var at = rootId
        for (name in path) {
            at = folderNamed(at, name)?.id ?: return null
        }
        return at
    }

    /** The longest part of [path] that still exists (a folder may have gone meanwhile). */
    fun existingPrefix(path: List<String>): List<String> {
        var kept = path
        while (kept.isNotEmpty() && folderAt(kept) == null) kept = kept.dropLast(1)
        return kept
    }

    /** Names from the vault folder down to [id] itself; null when not in the tree. */
    fun pathOf(id: String): List<String>? {
        if (id == rootId) return emptyList()
        val names = ArrayList<String>()
        var at = byId[id] ?: return null
        var guard = 0
        while (true) {
            names += at.name
            if (at.parent == rootId) break
            at = byId[at.parent] ?: return null
            if (++guard > MAX_DEPTH) return null
        }
        return names.asReversed()
    }

    /** Every file below [folderId], at any depth. */
    fun filesUnder(folderId: String): List<VNode> {
        val out = ArrayList<VNode>()
        val stack = ArrayDeque<String>().apply { add(folderId) }
        while (stack.isNotEmpty()) {
            childrenOf(stack.removeLast()).forEach { if (it.folder) stack.add(it.id) else out += it }
        }
        return out
    }

    fun allFiles(): Sequence<VNode> = byId.values.asSequence().filter { !it.folder }

    /** Bytes of every file below [folderId]. */
    fun bytesUnder(folderId: String): Long = filesUnder(folderId).sumOf { it.size.coerceAtLeast(0) }

    /** Newest change below [folderId] (a folder sorts by what arrived in it last). */
    fun newestUnder(folderId: String): Long = filesUnder(folderId).maxOfOrNull { it.modified } ?: 0L

    fun plus(node: VNode): VaultTree = plusAll(listOf(node))

    /**
     * With [nodes] added (or changed: the last of an id wins). Each folder's
     * list is copied once however many arrive in it (a pack brings a hundred).
     */
    fun plusAll(nodes: Collection<VNode>): VaultTree {
        if (nodes.isEmpty()) return this
        val last = LinkedHashMap<String, VNode>()
        nodes.forEach { last[it.id] = it }
        val nextById = HashMap(byId)
        val leaving = HashMap<String, MutableSet<String>>()
        val arriving = HashMap<String, MutableList<String>>()
        last.values.forEach { node ->
            val old = nextById.put(node.id, node)
            if (old != null && old.parent != node.parent) leaving.getOrPut(old.parent) { HashSet() }.add(node.id)
            if (old == null || old.parent != node.parent) arriving.getOrPut(node.parent) { ArrayList() }.add(node.id)
        }
        val nextChildren = HashMap<String, List<String>>(children)
        (leaving.keys + arriving.keys).forEach { parent ->
            val gone = leaving[parent]
            val kept = children[parent].orEmpty().let { list -> if (gone == null) list else list.filter { it !in gone } }
            nextChildren[parent] = kept + arriving[parent].orEmpty()
        }
        return VaultTree(rootId, nextById, nextChildren)
    }

    /** Takes out [id] and everything below it. */
    fun minus(id: String): VaultTree {
        val node = byId[id] ?: return this
        val gone = HashSet<String>()
        val stack = ArrayDeque<String>().apply { add(id) }
        while (stack.isNotEmpty()) {
            val at = stack.removeLast()
            gone += at
            children[at].orEmpty().forEach(stack::add)
        }
        val nextById = byId.filterKeys { it !in gone }
        val nextChildren = HashMap<String, List<String>>(children)
        gone.forEach { nextChildren.remove(it) }
        nextChildren[node.parent] = nextChildren[node.parent].orEmpty() - id
        return VaultTree(rootId, nextById, nextChildren)
    }

    fun nodes(): Collection<VNode> = byId.values

    /** Totals of one folder and everything below it. */
    data class FolderStats(val bytes: Long, val files: Int, val newest: Long)

    /** Every folder's totals, worked out in one pass the first time they are asked for. */
    private val stats: Map<String, FolderStats> by lazy {
        val out = HashMap<String, FolderStats>()
        fun visit(id: String, depth: Int): FolderStats {
            out[id]?.let { return it }
            var bytes = 0L
            var files = 0
            var newest = 0L
            if (depth < MAX_DEPTH) {
                for (child in childrenOf(id)) {
                    if (child.folder) {
                        val s = visit(child.id, depth + 1)
                        bytes += s.bytes
                        files += s.files
                        newest = maxOf(newest, s.newest)
                    } else {
                        bytes += child.size.coerceAtLeast(0)
                        files++
                        newest = maxOf(newest, child.modified)
                    }
                }
            }
            return FolderStats(bytes, files, newest).also { out[id] = it }
        }
        visit(rootId, 0)
        out
    }

    fun statsOf(folderId: String): FolderStats = stats[folderId] ?: FolderStats(0, 0, 0)

    companion object {
        private const val MAX_DEPTH = 256

        fun empty(rootId: String) = VaultTree(rootId, emptyMap(), emptyMap())

        /**
         * From a flat list (a Drive listing). Items whose folder is not in the
         * list and is not the vault folder are left out: they cannot be reached.
         */
        fun of(rootId: String, nodes: Collection<VNode>): VaultTree {
            val byId = nodes.associateBy { it.id }
            val children = HashMap<String, MutableList<String>>()
            nodes.forEach { children.getOrPut(it.parent) { mutableListOf() }.add(it.id) }
            val reachable = HashSet<String>()
            val stack = ArrayDeque<String>().apply { add(rootId) }
            while (stack.isNotEmpty()) {
                children[stack.removeLast()].orEmpty().forEach { if (reachable.add(it)) stack.add(it) }
            }
            val kept = byId.filterKeys { it in reachable }
            val keptChildren = children.mapValues { (_, ids) -> ids.filter { it in reachable } }.filterKeys { it == rootId || it in reachable }
            return VaultTree(rootId, kept, keptChildren)
        }
    }
}

/** Index of a path for screens that address folders by their names. */
fun List<String>.key(): String = joinToString("/")
