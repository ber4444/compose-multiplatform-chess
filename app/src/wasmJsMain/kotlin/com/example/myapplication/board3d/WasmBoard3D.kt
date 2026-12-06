package com.example.myapplication.board3d

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.webgl.rememberWebGLRenderTarget
import androidx.compose.ui.unit.IntSize
import com.example.myapplication.GameViewModel
import com.example.myapplication.Set
import com.example.myapplication.WinState
import game.app.generated.resources.Res
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.collect
import org.w3c.dom.HTMLCanvasElement
import org.khronos.webgl.WebGLRenderingContext

class WasmChess3DSurface(
    val canvas: HTMLCanvasElement,
    val context: WebGLRenderingContext,
    override val widthPx: Int,
    override val heightPx: Int,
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
    val gameState by viewModel.gameState.collectAsState()
    val hideCanvas = gameState.pendingPromotion != null || 
                     gameState.winState != WinState.NONE || 
                     gameState.drawOffer == Set.BLACK

    val target = rememberWebGLRenderTarget(IntSize(768, 768))
    if (target == null) {
        Box(modifier) { Text("WebGL rendering is unavailable") }
        return
    }

    val widthPx = target.size.width.coerceAtLeast(1)
    val heightPx = target.size.height.coerceAtLeast(1)
    DisposableEffect(renderer, target) {
        renderer.attach(WasmChess3DSurface(target.htmlCanvas, target.webGLContext, widthPx, heightPx))
        onDispose { renderer.detach() }
    }

    LaunchedEffect(renderer, target) {
        val frameRenderer = renderer as? ComposeWebGlFrameRenderer ?: return@LaunchedEffect
        frameRenderer.renderRequests.collect {
            withFrameNanos {
                target.render { frameRenderer.renderInto(target.framebuffer) }
            }
        }
    }

    Image(
        painter = target.painter,
        contentDescription = "3D chessboard",
        modifier = modifier.graphicsLayer { alpha = if (hideCanvas) 0f else 1f },
    )
}

fun wasmBoard3DSupport(viewModel: GameViewModel): Board3DSupport? {
    return Board3DSupport(
        rendererFactory = { ThreeJsChessRenderer() },
        surfaceContent = { renderer, modifier ->
            WasmBoard3DSurface(renderer, modifier, viewModel)
        }
    )
}
