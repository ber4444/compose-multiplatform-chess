package com.example.myapplication.board3d

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import org.khronos.webgl.WebGLFramebuffer
import org.khronos.webgl.WebGLRenderingContext
import kotlinx.browser.document
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLScriptElement

/** Wasm renderers are invoked only while Compose's WebGL target is active. */
internal interface ComposeWebGlFrameRenderer {
    val renderRequests: SharedFlow<Unit>
    fun renderInto(framebuffer: WebGLFramebuffer)
}

/** Three.js renderer adapted from the archived Web renderer to draw into Compose's WebGL target. */
class ThreeJsChessRenderer : Chess3DBoardRenderer, ComposeWebGlFrameRenderer {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    // The first scene can be published while the Compose effect is starting its collector. Replay
    // the latest request so the initial resting board cannot be stranded before the first frame.
    private val pendingFrames = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)
    override val renderRequests: SharedFlow<Unit> = pendingFrames

    private var surface: WasmChess3DSurface? = null
    private var initJob: Job? = null
    private var pendingFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private var camera = OrbitCameraController.DEFAULT_WHITE_VIEW
    private var isReady = false
    private var isDisposed = false

    private val driver = Board3DAnimationDriver(
        scope = scope,
        onDirtyChanged = { dirty -> if (dirty) requestFrame() },
    ) { scene ->
        if (isReady && !isDisposed) {
            chess3dSetScene(scene.encode())
            requestFrame()
        }
    }

    override fun attach(surface: Chess3DSurface) {
        if (isDisposed) return
        val wasmSurface = surface as? WasmChess3DSurface ?: return
        if (this.surface?.canvas === wasmSurface.canvas) {
            chess3dResize(wasmSurface.widthPx, wasmSurface.heightPx)
            requestFrame()
            return
        }

        initJob?.cancel()
        if (this.surface != null) chess3dDispose()
        this.surface = wasmSurface
        isReady = false
        initJob = scope.launch {
            try {
                loadThreeJsModule()
                chess3dInit(wasmSurface.canvas, wasmSurface.context, wasmSurface.widthPx, wasmSurface.heightPx)

                repeat(200) {
                    if (chess3dIsReady()) {
                        isReady = true
                        camera = camera.copy(
                            aspect = wasmSurface.widthPx.toFloat() / wasmSurface.heightPx.coerceAtLeast(1),
                        )
                        applyCamera()
                        driver.setPosition(runCatching { Board3DSceneMapper.fromFen(pendingFen) }.getOrNull(), null)
                        driver.refresh()
                        return@launch
                    }
                    delay(50)
                }
                consoleError("[chess3d] Three.js renderer did not finish loading its assets")
            } catch (t: Throwable) {
                consoleError("[chess3d] attach failed: ${t.message}")
            }
        }
    }

    override fun detach() {
        initJob?.cancel()
        initJob = null
        isReady = false
        surface = null
        chess3dDispose()
    }

    override fun updatePosition(fen: String) = updatePosition(fen, null)

    override fun updatePosition(fen: String, transition: Board3DTransition?) {
        if (isDisposed) return
        pendingFen = fen
        driver.setPosition(runCatching { Board3DSceneMapper.fromFen(fen) }.getOrNull(), transition)
    }

    override fun setSelectedSquare(square: BoardSquare?) {
        if (!isDisposed) driver.setSelected(square)
    }

    override fun setHighlightedSquares(squares: List<HighlightedSquare>) {
        if (!isDisposed) driver.setHighlighted(squares)
    }

    override fun onUserInteraction(event: Board3DInput) {
        if (isDisposed) return
        when (event) {
            is Board3DInput.SetCamera -> {
                camera = event.camera
                applyCamera()
                driver.markDirty()
                requestFrame()
            }
            is Board3DInput.Resize -> {
                if (event.widthPx > 0 && event.heightPx > 0) {
                    camera = camera.copy(aspect = event.widthPx.toFloat() / event.heightPx)
                    if (isReady) chess3dResize(event.widthPx, event.heightPx)
                    applyCamera()
                    driver.markDirty()
                    requestFrame()
                }
            }
            else -> Unit
        }
    }

    override fun renderInto(framebuffer: WebGLFramebuffer) {
        if (isReady && !isDisposed) chess3dRender(framebuffer)
    }

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        isReady = false
        initJob?.cancel()
        driver.cancel()
        scope.cancel()
        chess3dDispose()
    }

    private fun applyCamera() {
        if (!isReady || isDisposed) return
        chess3dSetCamera(
            camera.position.x, camera.position.y, camera.position.z,
            camera.target.x, camera.target.y, camera.target.z,
            camera.up.x, camera.up.y, camera.up.z,
            camera.fovYDegrees, camera.aspect,
        )
        requestFrame()
    }

    private fun requestFrame() {
        pendingFrames.tryEmit(Unit)
    }
}

private suspend fun loadThreeJsModule() {
    if (isThreeJsLoaded()) return
    val script = document.createElement("script") as HTMLScriptElement
    script.type = "module"
    script.src = "chess3d-three-renderer.js"
    document.head!!.appendChild(script)
    repeat(100) {
        if (isThreeJsLoaded()) return
        delay(100)
    }
    error("Three.js renderer module did not load")
}

private fun isThreeJsLoaded(): Boolean = js("(typeof window.chess3d !== 'undefined')")
private fun chess3dIsReady(): Boolean = js("(window.chess3d && window.chess3d.ready === true)")

@JsFun("(canvas, context, width, height) => { window.chess3d.init(canvas, context, width, height); }")
private external fun chess3dInit(canvas: HTMLCanvasElement, context: WebGLRenderingContext, width: Int, height: Int)

@JsFun("(s) => { if (window.chess3d) window.chess3d.setScene(s); }")
private external fun chess3dSetScene(s: String)

@JsFun("(px,py,pz,tx,ty,tz,ux,uy,uz,fov,aspect) => { if (window.chess3d) window.chess3d.setCamera(px,py,pz,tx,ty,tz,ux,uy,uz,fov,aspect); }")
private external fun chess3dSetCamera(
    px: Float, py: Float, pz: Float, tx: Float, ty: Float, tz: Float,
    ux: Float, uy: Float, uz: Float, fov: Float, aspect: Float,
)

@JsFun("(w, h) => { if (window.chess3d) window.chess3d.resize(w, h); }")
private external fun chess3dResize(w: Int, h: Int)

@JsFun("(framebuffer) => { if (window.chess3d) window.chess3d.renderInto(framebuffer); }")
private external fun chess3dRender(framebuffer: WebGLFramebuffer)

@JsFun("(msg) => console.error(msg)")
private external fun consoleError(msg: String)

@JsFun("() => { if (window.chess3d) window.chess3d.dispose(); }")
private external fun chess3dDispose()
