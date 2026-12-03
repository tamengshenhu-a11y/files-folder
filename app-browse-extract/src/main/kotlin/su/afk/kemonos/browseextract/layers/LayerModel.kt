package su.afk.kemonos.browseextract.layers

/**
 * A layered picture (PSD or CLIP) as this app needs it: the layer tree and a
 * way to read each layer's pixels. Nothing is decoded up front: a big PSD is
 * hundreds of megabytes, and only the layers that are shown get read.
 *
 * Layers are listed bottom to top, like they are painted.
 */
class LayerDoc(
    val width: Int,
    val height: Int,
    val layers: List<LayerNode>,
    val format: Format,
    /** The picture as the drawing program saved it, all layers as they were. null: the file has none. */
    val merged: LayerPixels?,
    /** Why layer pixels cannot be shown; null when they can. The merged picture is shown instead. */
    val limitation: String? = null,
    /** The open file behind the pixels. */
    private val resources: java.io.Closeable? = null,
) : java.io.Closeable {

    override fun close() {
        runCatching { resources?.close() }
    }

    enum class Format { PSD, CLIP }

    /** Every node, depth first, bottom to top inside each group. */
    fun allNodes(): List<LayerNode> = buildList {
        fun walk(nodes: List<LayerNode>) {
            nodes.forEach { node ->
                add(node)
                if (node is LayerNode.Group) walk(node.children)
            }
        }
        walk(layers)
    }
}

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun intersect(other: Box): Box = Box(
        maxOf(left, other.left), maxOf(top, other.top),
        minOf(right, other.right), minOf(bottom, other.bottom),
    )

    companion object {
        val EMPTY = Box(0, 0, 0, 0)
    }
}

sealed class LayerNode {
    /** Stable within one opened file: the toggles are kept by it. */
    abstract val id: Int
    abstract val name: String

    /** Shown when the file was saved. */
    abstract val visible: Boolean

    /** 0..255. */
    abstract val opacity: Int
    abstract val blend: Blend

    /** Clipped to the layer below it (Photoshop's clipping mask, CLIP STUDIO's "clip to layer below"). */
    abstract val clipped: Boolean

    class Pixels(
        override val id: Int,
        override val name: String,
        override val visible: Boolean,
        override val opacity: Int,
        override val blend: Blend,
        override val clipped: Boolean,
        /** Photoshop's fill opacity: the layer's own pixels only. 0..255. */
        val fillOpacity: Int = 255,
        val pixels: LayerPixels?,
        val mask: MaskPixels? = null,
    ) : LayerNode()

    class Group(
        override val id: Int,
        override val name: String,
        override val visible: Boolean,
        override val opacity: Int,
        override val blend: Blend,
        override val clipped: Boolean,
        val children: List<LayerNode>,
        val mask: MaskPixels? = null,
    ) : LayerNode()

    /** A layer this app does not draw (adjustment, fill, vector): listed so the tree matches the program's. */
    class Other(
        override val id: Int,
        override val name: String,
        override val visible: Boolean,
        override val opacity: Int,
        override val blend: Blend,
        override val clipped: Boolean,
        val kind: String,
    ) : LayerNode()
}

/** A layer's pixels at full size, read a band of rows at a time. */
interface LayerPixels {
    /** Where the pixels are, in document pixels. */
    val bounds: Box

    /**
     * Writes rows [y0, y1) (document rows, inside [bounds]) into [out] as
     * premultiplied ARGB, [bounds].width pixels per row.
     */
    fun readRows(y0: Int, y1: Int, out: IntArray)

    /** Drops what was unpacked for reading, once the layer has been read. */
    fun release() = Unit
}

/** A mask: 255 shows the layer, 0 hides it. Outside [bounds] it is [outside]. */
interface MaskPixels {
    val bounds: Box
    val outside: Int

    /** Writes rows [y0, y1) inside [bounds] into [out], [bounds].width bytes per row. */
    fun readRows(y0: Int, y1: Int, out: ByteArray)
}

/** Which layers are on: the saved state, with the person's toggles on top. */
class Visibility(private val overrides: Map<Int, Boolean> = emptyMap()) {
    fun isOn(node: LayerNode): Boolean = overrides[node.id] ?: node.visible

    fun with(node: LayerNode, on: Boolean): Visibility =
        Visibility(if (on == node.visible) overrides - node.id else overrides + (node.id to on))

    val changed: Boolean get() = overrides.isNotEmpty()
    val toggles: Map<Int, Boolean> get() = overrides
}
