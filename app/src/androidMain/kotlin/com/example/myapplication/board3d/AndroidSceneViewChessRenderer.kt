package com.example.myapplication.board3d

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel

/**
 * Compose-observable state holder implementing [Chess3DBoardRenderer] for the SceneView backend.
 *
 * SceneView owns the Filament Engine / render lifecycle through its composable, so
 * [attach], [detach], and [dispose] are all no-ops here.  All mutable state is exposed as
 * [mutableStateOf] snapshot state so that [AndroidBoard3DSurface] recomposes automatically
 * whenever the position or camera changes.
 *
 * Animation is delegated to the shared [Board3DAnimationDriver]: each frame it publishes the
 * interpolated scene (move arc hop + selection bounce). Only its [BoardLook] is snapshot state; the
 * piece transforms go to [sceneListener], which writes them to the nodes without recomposing
 * anything. Don't make [boardScene] snapshot state again: see [PieceTransforms]. Selection is shown
 * by bouncing the piece, not a coloured disc.
 */
class AndroidSceneViewChessRenderer(
    val glbBytes: ByteArray,
) : Chess3DBoardRenderer {

    /** The last published scene, transforms included. Deliberately not observable. */
    internal var boardScene: Board3DScene? = null
        private set

    internal var boardLook by mutableStateOf(BoardLook())
        private set

    /** Receives every published scene, on the main thread. */
    internal var sceneListener: ((Board3DScene, BoardLook) -> Unit)? = null

    private var _cameraParams by mutableStateOf(OrbitCameraController.DEFAULT_WHITE_VIEW)
    val cameraParams: CameraParams get() = _cameraParams

    // No dirty signal here. Up to sceneview 4.37 this class mirrored the driver's `isDirty` into
    // Compose state to drive SceneView's `isRendering`; 4.38 removed that parameter, and its default
    // `FrameRatePolicy.OnDemand` now wakes on what this renderer changes (nodes moving, the camera
    // node, async loads). The few Filament writes it cannot see are invalidated explicitly in
    // AndroidBoard3DSurface.
    private val animScope = CoroutineScope(Dispatchers.Main)
    private val driver = Board3DAnimationDriver(animScope) { scene ->
        val look = scene.look()
        boardScene = scene
        boardLook = look // structural equality: an animation frame leaves it unchanged
        sceneListener?.invoke(scene, look)
    }

    override fun attach(surface: Chess3DSurface) {}
    override fun detach() {}

    override fun updatePosition(fen: String) = updatePosition(fen, null)

    override fun updatePosition(fen: String, transition: Board3DTransition?) {
        driver.setPosition(runCatching { Board3DSceneMapper.fromFen(fen) }.getOrNull(), transition)
    }

    override fun onUserInteraction(event: Board3DInput) {
        when (event) {
            is Board3DInput.SetCamera -> _cameraParams = event.camera
            is Board3DInput.Resize -> {
                if (event.heightPx > 0) {
                    _cameraParams = _cameraParams.copy(aspect = event.widthPx.toFloat() / event.heightPx.toFloat())
                }
            }
            else -> Unit
        }
    }

    override fun setSelectedSquare(square: BoardSquare?) {
        driver.setSelected(square)
    }

    override fun setHighlightedSquares(squares: List<HighlightedSquare>) {
        driver.setHighlighted(squares)
    }

    override fun dispose() {
        driver.cancel()
        animScope.cancel()
    }
}
