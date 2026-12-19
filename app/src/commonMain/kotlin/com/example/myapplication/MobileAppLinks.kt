package com.example.myapplication

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import game.app.generated.resources.Res
import game.app.generated.resources.app_store_badge
import game.app.generated.resources.google_play_badge
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

/**
 * The store pages the README also links, copied into the web page's phone-and-tablet landing in
 * `wasmJsMain/resources/index.html` (kept in step by `WebMobileLandingTest`). The iOS and Mac apps
 * share one App Store page, so [APP_STORE_URL] serves both.
 */
internal const val GOOGLE_PLAY_URL = "https://play.google.com/store/apps/details?id=io.github.ber4444.chess"
internal const val APP_STORE_URL = "https://apps.apple.com/us/app/ai-chess-coach-3d/id6834273668"

/** Served by GitHub Pages from `docs/store/privacy-policy.html` on `main` (see `web-release.yml`). */
internal const val PRIVACY_POLICY_URL = "https://ber4444.github.io/compose-multiplatform-chess/"

/**
 * The store badges' height. Apple's minimum on screen is 40 px, and Google Play's badge has to be
 * the same height as the other stores' badges or taller, so both use this one value.
 */
internal val StoreBadgeHeight = 40.dp

/**
 * The clear space both brands require around their badge: a quarter of its height, kept free of
 * text and other graphics. It is padding outside the click target, not part of it.
 */
internal val StoreBadgeClearSpace = StoreBadgeHeight / 4

/**
 * The web build's pointer to the mobile apps, shown under the board (`AppRoot(belowBoard = …)`):
 * a short line, Apple's and Google's official store badges, then the privacy policy, which covers
 * the web version as well as the apps.
 *
 * The web build hides the AI assistants (`aiAssistantsEnabled = false`), so this line says where
 * they are instead of leaving them silently missing. The badges are the stores' own artwork, in
 * `composeResources/drawable`: `app_store_badge.xml` is Apple's SVG converted path for path, and
 * `google_play_badge.png` is Google's PNG with only its transparent margin trimmed. Neither may be
 * recoloured, cropped or redrawn. Apple asks for its
 * badge to lead a lineup of store badges, so it comes first. A [FlowRow] lets a narrow side rail
 * wrap the badges onto their own lines instead of shrinking them below the brands' minimum size.
 * Links open through the platform `UriHandler`, which on wasm is a new browser tab.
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
    FlowRow(
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .testTag("mobile_app_links"),
    ) {
        Text(
            text = "AI coaching features are in the mobile apps:",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        StoreBadge(
            badge = Res.drawable.app_store_badge,
            description = "Download on the App Store",
            url = APP_STORE_URL,
            tag = "app_store_badge",
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        StoreBadge(
            badge = Res.drawable.google_play_badge,
            description = "Get it on Google Play",
            url = GOOGLE_PLAY_URL,
            tag = "google_play_badge",
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        Text(
            text = buildAnnotatedString {
                // No-break spaces keep "Privacy" and "policy" on one line in a narrow window.
                withLink(LinkAnnotation.Url(PRIVACY_POLICY_URL, linkStyles)) {
                    append("Privacy policy".replace(' ', '\u00A0'))
                }
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .testTag("privacy_policy_link"),
        )
    }
}

/**
 * One store badge at [StoreBadgeHeight], its width following the artwork's own aspect ratio so it
 * is never stretched, with the required clear space around it. [description] is the badge's own
 * wording, which screen readers announce as the control's name.
 */
@Composable
private fun StoreBadge(
    badge: DrawableResource,
    description: String,
    url: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val painter = painterResource(badge)
    val size = painter.intrinsicSize
    Image(
        painter = painter,
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .padding(StoreBadgeClearSpace)
            .height(StoreBadgeHeight)
            .aspectRatio(size.width / size.height)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(role = Role.Button, onClickLabel = "Open $description") { uriHandler.openUri(url) }
            .testTag(tag),
    )
}
