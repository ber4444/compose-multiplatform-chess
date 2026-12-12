package com.example.myapplication

import co.touchlab.kermit.Logger
import com.example.myapplication.persistence.nowEpochMillis
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.Storage

/**
 * What the web page does when the browser takes away a WebGL context it draws with: it reloads,
 * and the game comes back from its autosave.
 *
 * **Compose's own canvas cannot come back in place.** Skiko 0.156.1 (CMP 1.13.0) does not call
 * `preventDefault()` on `webglcontextlost`, so the browser never restores the context, and it has
 * no way to rebuild its Skia `DirectContext` if it did. The composition keeps running behind a
 * canvas that never paints again (CMP-10898; the proposed Skiko fix, JetBrains/skiko#1373, notes
 * that `WebGLRenderTarget` would still need a Compose follow-up). The Three.js board draws into that
 * same context through `rememberWebGLRenderTarget`. The Filament board's overlay canvas has a context
 * of its own, and filament.js does not restore it either, so that loss leaves an empty board.
 *
 * A reload costs little. The game is autosaved on every move (`CurrentGameStore`, synchronously into
 * `localStorage`), settings and history the same way, and the bundle comes from the HTTP cache. It
 * loses the open screen, the selected square and an engine move in flight; the engine starts its
 * move again after the reload.
 *
 * **One automatic reload per [RELOAD_GUARD_MS].** A loss that comes back right after a reload (a
 * GPU that keeps resetting) shows [showGraphicsLostNotice] instead, so the page cannot reload in a
 * loop. If the browser then refuses WebGL altogether, `ComposeViewport` shows its own "This
 * application requires WebGL2" text at startup, so neither path ends on a blank page.
 *
 * Remove this once Compose recovers its canvas by itself (CMP-10898 and the `WebGLRenderTarget`
 * follow-up).
 */
internal class WebGlContextLossRecovery(
    private val storage: Storage?,
    private val nowMs: () -> Double = { nowEpochMillis().toDouble() },
    private val reloadPage: () -> Unit = { window.location.reload() },
    private val showNotice: (reload: () -> Unit) -> Unit = { reload -> showGraphicsLostNotice(reload) },
) {
    private var responded = false

    /**
     * Answers the first loss only. A GPU reset loses every context on the page at once, Compose's and
     * the Filament overlay's, and the second event must not see the reload the first one just recorded.
     */
    fun onContextLost() {
        if (responded) return
        responded = true
        val lastReload = runCatching { storage?.getItem(LAST_RELOAD_KEY)?.toDoubleOrNull() }.getOrNull()
        when (contextLossResponse(nowMs(), lastReload, storageAvailable = storage != null)) {
            ContextLossResponse.RELOAD -> {
                Logger.w(tag = TAG) { "WebGL context lost; reloading to resume the autosaved game" }
                reload()
            }
            ContextLossResponse.NOTICE -> {
                Logger.w(tag = TAG) { "WebGL context lost; a reload was just tried (or cannot be tracked), so asking first" }
                showNotice(::reload)
            }
        }
    }

    /** Every reload this class starts, automatic or from the notice's button, restarts the guard. */
    private fun reload() {
        runCatching { storage?.setItem(LAST_RELOAD_KEY, nowMs().toString()) }
        reloadPage()
    }

    companion object {
        /** `sessionStorage` key: per tab, kept across a reload, gone with the tab. */
        const val LAST_RELOAD_KEY = "chess.webglContextLoss.lastReloadMs"
        const val RELOAD_GUARD_MS = 60_000.0
        private const val TAG = "WebGlContextLoss"
    }
}

internal enum class ContextLossResponse { RELOAD, NOTICE }

/**
 * Reload, unless the page reloaded itself under [WebGlContextLossRecovery.RELOAD_GUARD_MS] ago.
 * Without storage there is no way to tell a loop from a one-off, so the user decides.
 */
internal fun contextLossResponse(
    nowMs: Double,
    lastReloadMs: Double?,
    storageAvailable: Boolean = true,
): ContextLossResponse {
    if (!storageAvailable) return ContextLossResponse.NOTICE
    if (lastReloadMs == null) return ContextLossResponse.RELOAD
    val sinceReload = nowMs - lastReloadMs
    // A clock that went backwards says nothing about a loop: reload.
    return if (sinceReload >= 0 && sinceReload < WebGlContextLossRecovery.RELOAD_GUARD_MS) {
        ContextLossResponse.NOTICE
    } else {
        ContextLossResponse.RELOAD
    }
}

/**
 * Calls [onLost] when any WebGL context the page draws with is lost. Returns a function that removes
 * the listeners.
 *
 * `webglcontextlost` neither bubbles nor leaves a shadow tree, so one listener on `window` would hear
 * nothing. The listeners are in capture: on `document` for canvases in the page itself (the Filament
 * overlay), and on every open shadow root under [composeContainer] for Compose's own canvas, which
 * `ComposeViewport` puts in one. Call this after `ComposeViewport` has built that shadow root, i.e.
 * from inside its content.
 */
internal fun listenForWebGlContextLoss(composeContainer: Element, onLost: () -> Unit): () -> Unit {
    val listeners = addContextLostListeners(composeContainer, onLost)
    if (listeners.shadowRoots == 0) {
        // Compose's canvas would go uncovered: CMP stopped using an open shadow root.
        Logger.w(tag = "WebGlContextLoss") { "No open shadow root under the Compose container; only page canvases are covered" }
    }
    return { listeners.remove() }
}

/** Installs [WebGlContextLossRecovery] for the page. Returns a function that removes it. */
internal fun installWebGlContextLossRecovery(composeContainer: Element): () -> Unit {
    val storage = runCatching { window.sessionStorage }.getOrNull()
    val recovery = WebGlContextLossRecovery(storage)
    return listenForWebGlContextLoss(composeContainer) { recovery.onContextLost() }
}

internal const val GRAPHICS_LOST_NOTICE_ID = "GraphicsLostNotice"

/**
 * A plain-DOM notice over the dead canvas, with a button that reloads. It needs no WebGL, so it
 * still renders when nothing else on the page can.
 */
internal fun showGraphicsLostNotice(reload: () -> Unit): HTMLElement {
    (document.getElementById(GRAPHICS_LOST_NOTICE_ID) as? HTMLElement)?.let { return it }
    val notice = document.createElement("div") as HTMLElement
    notice.id = GRAPHICS_LOST_NOTICE_ID
    notice.setAttribute("role", "alert")
    notice.style.cssText = "position:fixed;inset:0;z-index:2147483647;display:flex;" +
        "flex-direction:column;align-items:center;justify-content:center;gap:16px;padding:24px;" +
        "box-sizing:border-box;text-align:center;color-scheme:light dark;background:Canvas;" +
        "color:CanvasText;font:17px/1.45 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif"
    val message = document.createElement("p") as HTMLElement
    message.style.cssText = "margin:0;max-width:26em"
    message.textContent = "The browser stopped this page's graphics. Your game is saved; reload to continue."
    val button = document.createElement("button") as HTMLElement
    button.style.cssText = "font:inherit;padding:10px 24px;cursor:pointer"
    button.textContent = "Reload"
    button.addEventListener("click", { reload() })
    notice.appendChild(message)
    notice.appendChild(button)
    document.body?.appendChild(notice)
    return notice
}

private external interface ContextLostListeners : JsAny {
    val shadowRoots: Int
    fun remove()
}

private fun addContextLostListeners(container: Element, onLost: () -> Unit): ContextLostListeners = js(
    """{
        const targets = [document];
        const visitHost = (el) => {
            if (el.shadowRoot) { targets.push(el.shadowRoot); visitTree(el.shadowRoot); }
        };
        const visitTree = (root) => { for (const el of root.querySelectorAll('*')) visitHost(el); };
        visitHost(container);
        visitTree(container);
        const listener = () => onLost();
        for (const t of targets) t.addEventListener('webglcontextlost', listener, true);
        return {
            shadowRoots: targets.length - 1,
            remove: () => { for (const t of targets) t.removeEventListener('webglcontextlost', listener, true); },
        };
    }"""
)
