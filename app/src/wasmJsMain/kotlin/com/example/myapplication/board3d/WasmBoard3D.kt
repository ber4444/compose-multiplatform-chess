package com.example.myapplication.board3d

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.webgl.rememberWebGLRenderTarget
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.example.myapplication.GameViewModel
import com.example.myapplication.persistence.AppSettings
import com.example.myapplication.persistence.Web3DRenderer
import com.example.myapplication.Set
import com.example.myapplication.WinState
import game.app.generated.resources.Res
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import org.w3c.dom.HTMLCanvasElement
import org.khronos.webgl.WebGLRenderingContext
import kotlinx.browser.document
import kotlinx.browser.window
import kotlin.math.roundToInt

class WasmChess3DSurface(
    val canvas: HTMLCanvasElement,
    override val widthPx: Int,
    override val heightPx: Int,
    val context: WebGLRenderingContext? = null,
) : Chess3DSurface

internal data class CssRect(val left: Double, val top: Double, val width: Double, val height: Double)

internal data class OverlayCanvasStacking(
    val insertAsFirstBodyChild: Boolean,
    val pointerEvents: String,
)

internal fun overlayCanvasStacking() = OverlayCanvasStacking(
    insertAsFirstBodyChild = true,
    pointerEvents = "none",
)

@Suppress("UNUSED_PARAMETER")
internal fun overlayCssRect(boundsInWindow: Rect, devicePixelRatio: Double): CssRect {
    return CssRect(
        left = boundsInWindow.left.toDouble(),
        top = boundsInWindow.top.toDouble(),
        width = boundsInWindow.width.toDouble(),
        height = boundsInWindow.height.toDouble()
    )
}

internal fun overlayPhysicalSize(css: CssRect, devicePixelRatio: Double): Pair<Int, Int> {
    return Pair(
        (css.width * devicePixelRatio).toInt().coerceAtLeast(1),
        (css.height * devicePixelRatio).toInt().coerceAtLeast(1)
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun WasmBoard3DSurface(
    renderer: Chess3DBoardRenderer, 
    modifier: Modifier,
    viewModel: GameViewModel
) {
    if (renderer is FilamentWasmChessRenderer) {
        FilamentWasmBoard3DSurface(renderer, modifier, viewModel)
        return
    }
    ThreeJsWasmBoard3DSurface(renderer, modifier, viewModel)
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun ThreeJsWasmBoard3DSurface(
    renderer: Chess3DBoardRenderer,
    modifier: Modifier,
    viewModel: GameViewModel,
) {
    val gameState by viewModel.gameState.collectAsState()
    val hideCanvas = gameState.pendingPromotion != null || 
                     gameState.winState != WinState.NONE || 
                     gameState.drawOffer == Set.BLACK

    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val rendererScale = (renderer as? ThreeJsChessRenderer)?.targetScale ?: 1f
        val requestedSize = with(density) {
            fun dimensionPx(value: Float): Int =
                if (value.isFinite()) (value * rendererScale).roundToInt().coerceIn(1, 2048) else 768
            IntSize(dimensionPx(maxWidth.toPx()), dimensionPx(maxHeight.toPx()))
        }
        val target = rememberWebGLRenderTarget(requestedSize)
        if (target == null) {
            Box(Modifier.fillMaxSize()) { Text("WebGL rendering is unavailable") }
            return@BoxWithConstraints
        }

        // Size the renderer from requestedSize, not target.size: target.size stays IntSize.Zero until
        // the first render, and render {} reallocates the framebuffer to requestedSize before it
        // runs the block, so requestedSize is what renderInto() actually draws into.
        val widthPx = requestedSize.width
        val heightPx = requestedSize.height
        val frameRenderer = renderer as? ComposeWebGlFrameRenderer
        val failureFlow: kotlinx.coroutines.flow.StateFlow<String?> =
            frameRenderer?.failureMessage ?: remember { MutableStateFlow<String?>(null) }
        val rendererFailure by failureFlow.collectAsState()
        DisposableEffect(renderer, target) {
            renderer.attach(WasmChess3DSurface(target.htmlCanvas, widthPx, heightPx, target.webGLContext))
            onDispose { renderer.detach() }
        }
        // The target object survives size changes (window resize, rotation, panel changes), so the
        // attach above runs once. Pass later sizes on so the viewport and aspect follow the texture.
        LaunchedEffect(renderer, widthPx, heightPx) {
            renderer.onUserInteraction(Board3DInput.Resize(widthPx, heightPx))
        }

        LaunchedEffect(renderer, target) {
            val activeFrameRenderer = frameRenderer ?: return@LaunchedEffect
            activeFrameRenderer.renderRequests.collect {
                withFrameNanos {
                    target.render { activeFrameRenderer.renderInto(target.framebuffer) }
                }
            }
        }

        if (rendererFailure == null) {
            Image(
                painter = target.painter,
                contentDescription = "3D chessboard",
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (hideCanvas) 0f else 1f },
            )
        } else {
            Box(Modifier.fillMaxSize()) { Text(rendererFailure!!) }
        }
    }
}

/** Filament owns a DOM canvas and render loop; keep its original overlay surface separate from Compose's WebGL target. */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun FilamentWasmBoard3DSurface(
    renderer: FilamentWasmChessRenderer,
    modifier: Modifier,
    viewModel: GameViewModel,
) {
    val gameState by viewModel.gameState.collectAsState()
    val hideCanvas = gameState.pendingPromotion != null ||
        gameState.winState != WinState.NONE ||
        gameState.drawOffer == Set.BLACK

    DisposableEffect(renderer) {
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        val stacking = overlayCanvasStacking()
        canvas.id = "board3d-overlay"
        canvas.style.setProperty("position", "absolute")
        canvas.style.setProperty("pointer-events", stacking.pointerEvents)
        document.body?.let { body ->
            if (stacking.insertAsFirstBodyChild) body.insertBefore(canvas, body.firstChild)
            else body.appendChild(canvas)
        }
        onDispose {
            renderer.detach()
            canvas.remove()
        }
    }

    LaunchedEffect(hideCanvas) {
        (document.getElementById("board3d-overlay") as? HTMLCanvasElement)
            ?.style?.setProperty("visibility", if (hideCanvas) "hidden" else "visible")
    }

    val overlayModifier = Modifier.then(modifier).onGloballyPositioned { coordinates ->
        val canvas = document.getElementById("board3d-overlay") as? HTMLCanvasElement ?: return@onGloballyPositioned
        val bounds = coordinates.boundsInWindow()
        val css = overlayCssRect(bounds, window.devicePixelRatio)
        canvas.style.setProperty("left", "${css.left}px")
        canvas.style.setProperty("top", "${css.top}px")
        canvas.style.setProperty("width", "${css.width}px")
        canvas.style.setProperty("height", "${css.height}px")
        val (physicalWidth, physicalHeight) = overlayPhysicalSize(css, window.devicePixelRatio)
        if (canvas.width != physicalWidth || canvas.height != physicalHeight) {
            canvas.width = physicalWidth
            canvas.height = physicalHeight
            renderer.attach(WasmChess3DSurface(canvas, physicalWidth, physicalHeight))
        }
    }

    Box(modifier = overlayModifier.drawBehind {
        drawRect(Color.Black, blendMode = BlendMode.Clear)
    })
}

fun wasmBoard3DSupport(viewModel: GameViewModel, settings: AppSettings): Board3DSupport? {
    return Board3DSupport(
        rendererFactory = {
            when (settings.web3DRenderer.value) {
                Web3DRenderer.FILAMENT -> FilamentWasmChessRenderer()
                Web3DRenderer.THREE_JS -> ThreeJsChessRenderer()
            }
        },
        surfaceContent = { renderer, modifier ->
            WasmBoard3DSurface(renderer, modifier, viewModel)
        }
    )
}
