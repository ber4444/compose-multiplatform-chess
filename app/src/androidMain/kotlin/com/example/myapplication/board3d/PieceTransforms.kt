package com.example.myapplication.board3d

/** What a piece slot shows, without where it is: the part of a [Piece3DInstance] composition needs. */
internal data class PieceLook(val kind: PieceKind, val color: PieceColor)

/**
 * The part of a [Board3DScene] that changes when the *position* changes rather than on every
 * animation frame. [AndroidBoard3DSurface] composes from this, so an arc hop or a selection bounce,
 * which only moves pieces, recomposes nothing.
 */
internal data class BoardLook(
    val pieces: List<PieceLook> = emptyList(),
    val highlightedSquares: List<HighlightedSquare> = emptyList(),
)

internal fun Board3DScene.look() = BoardLook(
    pieces = pieces.map { PieceLook(it.kind, it.color) },
    highlightedSquares = highlightedSquares,
)

/**
 * Writes the piece transforms of each published scene straight to the pooled nodes, outside
 * composition. Main thread only, like every caller of it.
 *
 * Reading them in composition recomposed all 32 piece slots on every animation frame: about 3 ms of
 * a 6.3 ms main-thread frame on a Pixel 7a, for as long as a piece was selected.
 *
 * A scene whose [BoardLook] is not the composed one yet is **held back**: a capture, a promotion or a
 * new game reassigns slots, and moving the nodes before composition has swapped their meshes would
 * draw one frame of the old pieces on the new squares. [onComposed] writes it once they match.
 *
 * Slots are written only when their transform changed, because every node write requests a frame
 * (`FrameRatePolicy.OnDemand`).
 */
internal class PieceTransforms<N : Any>(
    slots: Int,
    private val write: (node: N, position: Vec3, rotationYDegrees: Float) -> Unit,
) {
    private val nodes = MutableList<N?>(slots) { null }
    private val writtenPosition = arrayOfNulls<Vec3>(slots)
    private val writtenRotation = FloatArray(slots)
    private var composed: BoardLook? = null

    /** Called when SceneView creates the slot's node, which starts at the origin. */
    fun attach(slot: Int, node: N) {
        nodes[slot] = node
        writtenPosition[slot] = null
    }

    fun onComposed(look: BoardLook, scene: Board3DScene?) {
        composed = look
        if (scene != null) onScene(scene, scene.look())
    }

    fun onScene(scene: Board3DScene, look: BoardLook) {
        if (look != composed) return
        scene.pieces.forEachIndexed { slot, piece ->
            val node = nodes.getOrNull(slot) ?: return@forEachIndexed
            if (writtenPosition[slot] == piece.position && writtenRotation[slot] == piece.rotationYDegrees) {
                return@forEachIndexed
            }
            write(node, piece.position, piece.rotationYDegrees)
            writtenPosition[slot] = piece.position
            writtenRotation[slot] = piece.rotationYDegrees
        }
    }
}
