package com.example.myapplication.board3d

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.khronos.webgl.WebGLFramebuffer
import org.khronos.webgl.WebGLRenderingContext
import org.w3c.dom.HTMLCanvasElement
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.JsAny

/** Wasm renderers are invoked only while Compose's WebGL target is active. */
internal interface ComposeWebGlFrameRenderer {
    val renderRequests: SharedFlow<Unit>
    val failureMessage: StateFlow<String?>
    fun renderInto(framebuffer: WebGLFramebuffer)
}

/**
 * Requested render profile; the renderer lowers it if the browser cannot support it (see
 * threejs-renderer/src/quality-profile.js). Every profile tone-maps and encodes sRGB.
 */
enum class ThreeJsQuality(internal val jsName: String) {
    /** 8-bit target without MSAA or post effects. */
    MINIMAL("minimal"),
    /** 8-bit target with MSAA, no bloom or SMAA. */
    PERFORMANCE("performance"),
    /** HDR target, MSAA, bloom and SMAA: the Android reference look. */
    BALANCED("balanced"),
}

data class ThreeJsRendererConfig(
    val resolutionScale: Float = 1f,
    val quality: ThreeJsQuality = ThreeJsQuality.BALANCED,
)

class ThreeJsChessRenderer(
    private val config: ThreeJsRendererConfig = ThreeJsRendererConfig(),
) : Chess3DBoardRenderer, ComposeWebGlFrameRenderer {
    val targetScale: Float = config.resolutionScale.coerceIn(0.5f, 2f)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    // The first scene can be published while the Compose effect is starting its collector. Replay
    // the latest request so the initial resting board cannot be stranded before the first frame.
    private val pendingFrames = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)
    private val mutableFailureMessage = MutableStateFlow<String?>(null)
    override val renderRequests: SharedFlow<Unit> = pendingFrames
    override val failureMessage: StateFlow<String?> = mutableFailureMessage

    private var surface: WasmChess3DSurface? = null
    private var initJob: Job? = null
    private var pendingFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private var camera = OrbitCameraController.DEFAULT_WHITE_VIEW
    private var isReady = false
    private var isDisposed = false
    private var jsRenderer: JsAny? = null
    // Latest drawing size; a resize can arrive while the asynchronous init is still loading assets.
    private var widthPx = 1
    private var heightPx = 1

    private val driver = Board3DAnimationDriver(
        scope = scope,
        onDirtyChanged = { dirty -> if (dirty) requestFrame() },
    ) { scene ->
        if (isReady && !isDisposed) {
            jsSetScene(jsRenderer!!, scene.encode())
            requestFrame()
        }
    }

    override fun attach(surface: Chess3DSurface) {
        if (isDisposed) return
        val wasmSurface = surface as? WasmChess3DSurface ?: return
        if (this.surface?.canvas === wasmSurface.canvas) {
            resizeTo(wasmSurface.widthPx, wasmSurface.heightPx)
            return
        }

        initJob?.cancel()
        if (jsRenderer != null) jsDispose(jsRenderer!!)
        jsRenderer = null
        this.surface = wasmSurface
        widthPx = wasmSurface.widthPx.coerceAtLeast(1)
        heightPx = wasmSurface.heightPx.coerceAtLeast(1)
        isReady = false
        mutableFailureMessage.value = null
        initJob = scope.launch {
            try {
                val context = wasmSurface.context
                    ?: error("Three.js requires the Compose-owned WebGL context")
                val initWidth = widthPx
                val initHeight = heightPx
                jsRenderer = createRenderer(
                    wasmSurface.canvas,
                    context,
                    initWidth,
                    initHeight,
                    config.quality.jsName,
                    onInvalidate = ::requestFrame,
                )
                isReady = true
                if (widthPx != initWidth || heightPx != initHeight) jsResize(jsRenderer!!, widthPx, heightPx)
                camera = camera.copy(aspect = widthPx.toFloat() / heightPx)
                applyCamera()
                driver.setPosition(runCatching { Board3DSceneMapper.fromFen(pendingFen) }.getOrNull(), null)
                driver.refresh()
            } catch (t: Throwable) {
                mutableFailureMessage.value = "3D board unavailable: ${t.message ?: "renderer initialization failed"}"
                consoleError("[chess3d] attach failed: ${t.message}")
            }
        }
    }

    override fun detach() {
        initJob?.cancel()
        initJob = null
        isReady = false
        surface = null
        mutableFailureMessage.value = null
        if (jsRenderer != null) jsDispose(jsRenderer!!)
        jsRenderer = null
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
            is Board3DInput.Resize -> resizeTo(event.widthPx, event.heightPx)
            else -> Unit
        }
    }

    override fun renderInto(framebuffer: WebGLFramebuffer) {
        if (isReady && !isDisposed) jsRender(jsRenderer!!, framebuffer)
    }

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        isReady = false
        initJob?.cancel()
        driver.cancel()
        scope.cancel()
        if (jsRenderer != null) jsDispose(jsRenderer!!)
        jsRenderer = null
    }

    private fun resizeTo(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        widthPx = width
        heightPx = height
        camera = camera.copy(aspect = width.toFloat() / height)
        if (isReady) jsResize(jsRenderer!!, width, height)
        applyCamera()
        driver.markDirty()
        requestFrame()
    }

    private fun applyCamera() {
        if (!isReady || isDisposed) return
        jsSetCamera(
            jsRenderer!!,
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

private suspend fun createRenderer(
    canvas: HTMLCanvasElement,
    context: WebGLRenderingContext,
    width: Int,
    height: Int,
    quality: String,
    onInvalidate: () -> Unit,
): JsAny = suspendCancellableCoroutine { continuation ->
    jsCreateRenderer(canvas, context, width, height, quality, onInvalidate, { renderer ->
        if (continuation.isActive) continuation.resume(renderer) else jsDispose(renderer)
    }, { message ->
        if (continuation.isActive) continuation.resumeWithException(IllegalStateException(message))
    })
}

// onInvalidate covers every frame the renderer asks for on its own: the skybox arriving after the
// board, context restoration, and a profile step-down after GL errors.
@JsFun("(canvas, context, width, height, quality, onInvalidate, onReady, onError) => { import(/* webpackIgnore: true */ new URL('chess3d-three-renderer.js', document.baseURI).href).then(m => { const api = m.createChess3DRenderer({ quality, onInvalidate }); return api.init(canvas, context, width, height).then(ok => { if (ok) onReady(api); else { const reason = api.lastError; api.dispose(); onError(reason ? 'Three.js renderer initialization failed: ' + reason : 'Three.js renderer initialization failed'); } }); }).catch(error => onError(String(error))); }")
private external fun jsCreateRenderer(
    canvas: HTMLCanvasElement, context: WebGLRenderingContext, width: Int, height: Int,
    quality: String,
    onInvalidate: () -> Unit, onReady: (JsAny) -> Unit, onError: (String) -> Unit,
)

@JsFun("(renderer, s) => renderer.setScene(s)")
private external fun jsSetScene(renderer: JsAny, s: String)

@JsFun("(renderer, px,py,pz,tx,ty,tz,ux,uy,uz,fov,aspect) => renderer.setCamera(px,py,pz,tx,ty,tz,ux,uy,uz,fov,aspect)")
private external fun jsSetCamera(
    renderer: JsAny,
    px: Float, py: Float, pz: Float, tx: Float, ty: Float, tz: Float,
    ux: Float, uy: Float, uz: Float, fov: Float, aspect: Float,
)

@JsFun("(renderer, w, h) => renderer.resize(w, h)")
private external fun jsResize(renderer: JsAny, w: Int, h: Int)

@JsFun("(renderer, framebuffer) => renderer.renderInto(framebuffer)")
private external fun jsRender(renderer: JsAny, framebuffer: WebGLFramebuffer)

@JsFun("(renderer) => renderer?.dispose()")
private external fun jsDispose(renderer: JsAny)

@JsFun("(msg) => console.error(msg)")
private external fun consoleError(msg: String)
