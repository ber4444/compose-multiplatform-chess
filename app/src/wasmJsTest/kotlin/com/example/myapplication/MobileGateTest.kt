package com.example.myapplication

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Which browsers the web page sends to the app stores instead of loading the board.
 *
 * The decision is `mobile-gate.js`, which `index.html` runs before it fetches `app.js`; it never
 * reaches Kotlin in the real page, because on a phone the Kotlin bundle is never loaded. These tests
 * drive that script itself, loaded into the karma page by `karma.config.d/mobile-gate.js`. The user
 * agents are real ones, reduced the way current Chrome reduces them.
 */
class MobileGateTest {

    @Test
    fun `an iPhone gets the store links`() {
        assertTrue(isMobile(IPHONE_SAFARI, maxTouchPoints = 5))
        assertTrue(isMobile(IPHONE_CHROME, maxTouchPoints = 5))
    }

    @Test
    fun `an iPad gets the store links although Safari calls it a Mac`() {
        // iPadOS Safari requests desktop sites by default, so its user agent is a Mac's; only the
        // touch points tell them apart. An iPhone's "Request Desktop Website" looks the same.
        assertTrue(isMobile(MAC_SAFARI, maxTouchPoints = 5))
    }

    @Test
    fun `an Android phone gets the store links`() {
        assertTrue(isMobile(ANDROID_PHONE_CHROME, maxTouchPoints = 5, uaDataMobile = true))
        assertTrue(isMobile(ANDROID_FIREFOX, maxTouchPoints = 5))
    }

    @Test
    fun `an Android tablet gets the store links although Chrome says it is not mobile`() {
        assertTrue(isMobile(ANDROID_TABLET_CHROME, maxTouchPoints = 5, uaDataMobile = false))
    }

    @Test
    fun `desktop browsers get the board`() {
        assertFalse(isMobile(MAC_SAFARI, maxTouchPoints = 0))
        assertFalse(isMobile(MAC_CHROME, maxTouchPoints = 0, uaDataMobile = false))
        assertFalse(isMobile(LINUX_FIREFOX, maxTouchPoints = 0))
    }

    @Test
    fun `a touchscreen laptop still gets the board`() {
        // Touch points alone are not a phone: only a Mac user agent with touch is an iPad.
        assertFalse(isMobile(WINDOWS_EDGE, maxTouchPoints = 10, uaDataMobile = false))
    }

    private fun isMobile(userAgent: String, maxTouchPoints: Int, uaDataMobile: Boolean? = null) =
        isMobileBrowser(userAgent, maxTouchPoints, uaDataMobile != null, uaDataMobile == true)

    private companion object {
        const val IPHONE_SAFARI = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"
        const val IPHONE_CHROME = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0.6778.73 Mobile/15E148 Safari/604.1"
        const val MAC_SAFARI = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"
        const val MAC_CHROME = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val ANDROID_PHONE_CHROME = "Mozilla/5.0 (Linux; Android 10; K) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val ANDROID_TABLET_CHROME = "Mozilla/5.0 (Linux; Android 10; K) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val ANDROID_FIREFOX = "Mozilla/5.0 (Android 14; Mobile; rv:132.0) Gecko/132.0 Firefox/132.0"
        const val LINUX_FIREFOX = "Mozilla/5.0 (X11; Linux x86_64; rv:132.0) Gecko/20100101 Firefox/132.0"
        const val WINDOWS_EDGE = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"
    }
}

/** A stand-in `navigator`: `userAgentData` exists only in Chromium, so it is optional here too. */
@JsFun(
    "(userAgent, maxTouchPoints, hasUaData, uaDataMobile) => window.chessMobileGate.isMobileBrowser({" +
        " userAgent, maxTouchPoints, userAgentData: hasUaData ? { mobile: uaDataMobile } : undefined })"
)
private external fun isMobileBrowser(
    userAgent: String,
    maxTouchPoints: Int,
    hasUaData: Boolean,
    uaDataMobile: Boolean,
): Boolean
