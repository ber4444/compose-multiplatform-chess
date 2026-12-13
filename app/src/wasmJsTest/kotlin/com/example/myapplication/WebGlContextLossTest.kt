package com.example.myapplication

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.w3c.dom.Element
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The web page's answer to a lost WebGL context: reload into the autosave, once per minute at
 * most, and otherwise a notice that needs no WebGL.
 *
 * The listener tests lose real contexts in the karma browser with `WEBGL_lose_context`, including
 * Compose's own canvas in a real `ComposeViewport`. What they cannot show is the app coming back
 * after the reload, because karma's page must not reload; that was checked by hand in Chrome on a
 * real GPU.
 */
class WebGlContextLossTest {

    private val cleanup = mutableListOf<() -> Unit>()

    @BeforeTest
    fun setUp() {
        window.sessionStorage.removeItem(WebGlContextLossRecovery.LAST_RELOAD_KEY)
        document.getElementById(GRAPHICS_LOST_NOTICE_ID)?.remove()
    }

    @AfterTest
    fun tearDown() {
        cleanup.asReversed().forEach { it() }
        cleanup.clear()
        window.sessionStorage.removeItem(WebGlContextLossRecovery.LAST_RELOAD_KEY)
        document.getElementById(GRAPHICS_LOST_NOTICE_ID)?.remove()
    }

    // ── the decision ──────────────────────────────────────────────────────────

    @Test
    fun `the first loss reloads`() {
        assertEquals(ContextLossResponse.RELOAD, contextLossResponse(nowMs = 1_000_000.0, lastReloadMs = null))
    }

    @Test
    fun `a loss soon after an automatic reload asks instead of reloading again`() {
        assertEquals(ContextLossResponse.NOTICE, contextLossResponse(nowMs = 1_030_000.0, lastReloadMs = 1_000_000.0))
        assertEquals(ContextLossResponse.NOTICE, contextLossResponse(nowMs = 1_000_000.0, lastReloadMs = 1_000_000.0))
    }

    @Test
    fun `a loss a minute after the last reload reloads again`() {
        assertEquals(ContextLossResponse.RELOAD, contextLossResponse(nowMs = 1_060_000.0, lastReloadMs = 1_000_000.0))
    }

    @Test
    fun `a clock that went backwards does not count as a loop`() {
        assertEquals(ContextLossResponse.RELOAD, contextLossResponse(nowMs = 900_000.0, lastReloadMs = 1_000_000.0))
    }

    @Test
    fun `without storage the user decides, because a loop could not be told apart`() {
        assertEquals(
            ContextLossResponse.NOTICE,
            contextLossResponse(nowMs = 1_000_000.0, lastReloadMs = null, storageAvailable = false),
        )
    }

    // ── the recovery ──────────────────────────────────────────────────────────

    @Test
    fun `a loss reloads once and records when`() {
        val page = FakePage(nowMs = 5_000_000.0)
        val recovery = page.recovery()

        recovery.onContextLost()
        // A GPU reset loses Compose's context and the Filament overlay's together.
        recovery.onContextLost()

        assertEquals(1, page.reloads)
        assertEquals(0, page.notices)
        assertEquals(5_000_000.0, lastRecordedReload())
    }

    @Test
    fun `a loss right after that reload shows the notice, and its button reloads`() {
        val page = FakePage(nowMs = 5_000_000.0)
        page.recovery().onContextLost()

        // The page after the reload: a new recovery, the same tab's sessionStorage.
        page.nowMs += 10_000.0
        page.recovery().onContextLost()
        assertEquals(1, page.reloads)
        assertEquals(1, page.notices)

        page.nowMs += 5_000.0
        page.noticeReload!!.invoke()
        assertEquals(2, page.reloads)
        // The manual reload restarts the guard too, so a GPU that keeps failing never loops.
        assertEquals(5_015_000.0, lastRecordedReload())
    }

    @Test
    fun `the notice is plain DOM with a working Reload button, shown once`() {
        var reloads = 0
        val notice = showGraphicsLostNotice { reloads++ }
        val again = showGraphicsLostNotice { reloads += 100 }

        assertTrue(notice === again, "a second loss must not stack a second notice")
        assertEquals(1, document.querySelectorAll("#$GRAPHICS_LOST_NOTICE_ID").length)
        assertEquals("alert", notice.getAttribute("role"))
        assertTrue(notice.textContent!!.contains("Your game is saved"))
        val button = notice.querySelector("button") as HTMLElement
        assertEquals("Reload", button.textContent)
        button.click()
        assertEquals(1, reloads)
    }

    // ── the listeners, on real WebGL contexts ─────────────────────────────────

    @Test
    fun `a loss inside an open shadow root is heard`() = realTime {
        val host = attach(document.createElement("div"))
        val shadow = attachOpenShadow(host)
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        shadow.appendChild(canvas)
        var losses = 0
        val stop = listenForWebGlContextLoss(host) { losses++ }
        cleanup += stop

        loseContext(canvas)
        awaitTrue { losses == 1 }
    }

    @Test
    fun `a loss on a canvas in the page is heard, like the Filament overlay's`() = realTime {
        val container = attach(document.createElement("div"))
        val overlay = attach(document.createElement("canvas")) as HTMLCanvasElement
        var losses = 0
        val stop = listenForWebGlContextLoss(container) { losses++ }
        cleanup += stop

        loseContext(overlay)
        awaitTrue { losses == 1 }
    }

    @Test
    fun `nothing is heard once the listeners are removed`() = realTime {
        val host = attach(document.createElement("div"))
        val shadow = attachOpenShadow(host)
        val inShadow = document.createElement("canvas") as HTMLCanvasElement
        shadow.appendChild(inShadow)
        val inPage = attach(document.createElement("canvas")) as HTMLCanvasElement
        var losses = 0
        listenForWebGlContextLoss(host) { losses++ }.invoke()

        loseContext(inShadow)
        loseContext(inPage)
        delay(300)
        assertEquals(0, losses)
    }

    /**
     * The assumption the listener rests on: CMP puts its canvas in an open shadow root under the
     * container. If a CMP update closes it, Compose's own canvas goes uncovered and this fails.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `losing Compose's own canvas in a real ComposeViewport is heard`() = realTime {
        val container = attach(document.createElement("div")) as HTMLElement
        container.style.cssText = "position:fixed;left:0;top:0;width:200px;height:120px"
        ComposeViewport(container) { Box(Modifier.fillMaxSize().background(Color.Red)) }
        val canvas = withTimeout(1_500) {
            var found: HTMLCanvasElement? = null
            while (found == null) {
                found = composeCanvasIn(container)
                if (found == null) delay(20)
            }
            found
        }
        assertNotNull(webGl2Of(canvas), "Compose's canvas has no WebGL2 context")
        var losses = 0
        val stop = listenForWebGlContextLoss(container) { losses++ }
        cleanup += stop

        loseContext(canvas)
        awaitTrue { losses == 1 }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private class FakePage(var nowMs: Double) {
        var reloads = 0
        var notices = 0
        var noticeReload: (() -> Unit)? = null

        fun recovery() = WebGlContextLossRecovery(
            storage = window.sessionStorage,
            nowMs = { nowMs },
            reloadPage = { reloads++ },
            showNotice = { reload -> notices++; noticeReload = reload },
        )
    }

    private fun lastRecordedReload(): Double? =
        window.sessionStorage.getItem(WebGlContextLossRecovery.LAST_RELOAD_KEY)?.toDouble()

    private fun attach(element: Element): Element {
        document.body!!.appendChild(element)
        cleanup += { element.remove() }
        return element
    }

    private fun loseContext(canvas: HTMLCanvasElement) {
        assertTrue(loseWebGlContext(canvas), "the karma browser gave this canvas no WebGL context to lose")
    }

    private suspend fun awaitTrue(condition: () -> Boolean) {
        withTimeout(1_500) { while (!condition()) delay(10) }
    }

    /** runTest skips delays in virtual time; these tests wait for real browser events. */
    private fun realTime(block: suspend () -> Unit) = runTest {
        withContext(Dispatchers.Default) { block() }
    }
}

private fun attachOpenShadow(host: Element): Element = js("host.attachShadow({ mode: 'open' })")

private fun loseWebGlContext(canvas: HTMLCanvasElement): Boolean = js(
    """{
        const gl = canvas.getContext('webgl2') || canvas.getContext('webgl');
        const ext = gl && gl.getExtension('WEBGL_lose_context');
        if (!ext) return false;
        ext.loseContext();
        return true;
    }"""
)

private fun webGl2Of(canvas: HTMLCanvasElement): JsAny? = js("canvas.getContext('webgl2')")

private fun composeCanvasIn(container: Element): HTMLCanvasElement? = js(
    """{
        const find = (root) => {
            for (const el of root.querySelectorAll('*')) {
                if (el.shadowRoot) {
                    const c = el.shadowRoot.querySelector('canvas') || find(el.shadowRoot);
                    if (c) return c;
                }
            }
            return null;
        };
        return find(container);
    }"""
)
