package com.example.myapplication

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp

/**
 * The store pages the README also links, copied into the web page's phone-and-tablet landing in
 * `wasmJsMain/resources/index.html` (kept in step by `WebMobileLandingTest`). The iOS app is on
 * the App Store; the Mac app is still a TestFlight beta with no public link, so it has none here.
 */
internal const val GOOGLE_PLAY_URL = "https://play.google.com/store/apps/details?id=io.github.ber4444.chess"
internal const val APP_STORE_URL = "https://apps.apple.com/us/app/ai-chess-coach-3d/id6834273668"

/** Served by GitHub Pages from `docs/store/privacy-policy.html` on `main` (see `web-release.yml`). */
internal const val PRIVACY_POLICY_URL = "https://ber4444.github.io/compose-multiplatform-chess/"

/**
 * The web build's pointer to the mobile apps, shown under the board (`AppRoot(belowBoard = …)`),
 * followed by the privacy policy, which covers the web version as well as the apps.
 *
 * The web build hides the AI assistants (`aiAssistantsEnabled = false`), so this line says where
 * they are instead of leaving them silently missing. Links open through the platform
 * `UriHandler`, which on wasm is a new browser tab.
 */
@Composable
fun MobileAppLinks(modifier: Modifier = Modifier) {
    val linkStyles = TextLinkStyles(
        style = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold),
        hoveredStyle = SpanStyle(
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline,
        ),
    )
    // Each link's words are joined by no-break spaces, so a narrow window wraps the line between
    // links rather than inside one ("Privacy" at the end of a line, "policy" on the next).
    val text = buildAnnotatedString {
        append("AI coaching features are in the mobile apps: ")
        withLink(LinkAnnotation.Url(GOOGLE_PLAY_URL, linkStyles)) { append(noBreak("Google Play")) }
        append(" · ")
        withLink(LinkAnnotation.Url(APP_STORE_URL, linkStyles)) { append(noBreak("App Store")) }
        append(" · ")
        withLink(LinkAnnotation.Url(PRIVACY_POLICY_URL, linkStyles)) { append(noBreak("Privacy policy")) }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp)
            .testTag("mobile_app_links"),
    )
}

private fun noBreak(label: String): String = label.replace(' ', '\u00A0')
