package com.example.myapplication

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The web page's phone-and-tablet landing (`wasmJsMain/resources/index.html`) is plain HTML,
 * because on a phone the Kotlin bundle is never loaded, so it cannot read [GOOGLE_PLAY_URL],
 * [TESTFLIGHT_URL] or [PRIVACY_POLICY_URL]. This keeps its copies in step with the constants
 * `MobileAppLinks` uses, and pins that the bundle stays behind the gate. Which browsers count as
 * mobile is `MobileGateTest`'s job.
 */
class WebMobileLandingTest {

    /** Tests run with `app/` as the working directory (see `ChessGlbCopiesInSyncTest`). */
    private val indexHtml = File("src/wasmJsMain/resources/index.html").readText()

    @Test
    fun `the landing links to the same store pages as the app`() {
        assertTrue("href=\"$GOOGLE_PLAY_URL\"" in indexHtml, "index.html lost or changed the Google Play link")
        assertTrue("href=\"$TESTFLIGHT_URL\"" in indexHtml, "index.html lost or changed the TestFlight link")
        assertTrue("href=\"$PRIVACY_POLICY_URL\"" in indexHtml, "index.html lost or changed the privacy policy link")
    }

    @Test
    fun `the bundle is imported only after the gate has run`() {
        val gate = indexHtml.indexOf("<script src=\"mobile-gate.js\"></script>")
        val import = indexHtml.indexOf("import('./app.js')")
        assertTrue(gate >= 0, "index.html no longer loads mobile-gate.js")
        assertTrue(import > gate, "app.js must be imported after mobile-gate.js has decided")
        // A <script src="app.js"> tag would download the whole bundle on phones as well.
        assertFalse(Regex("""<script[^>]*src="app\.js"""").containsMatchIn(indexHtml))
    }
}
