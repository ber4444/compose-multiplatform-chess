package com.example.myapplication

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.LinkAnnotation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The web build hides the paid assistant, Chat (`AppRoot(aiAssistantsEnabled = false)` → a null
 * callback), keeps the free Rules Q&A (wasm answers from the bundled rulebook, so `AppRoot` still
 * passes its callback), and shows the mobile-app links under the board. Pins that configuration,
 * plus the default every other platform relies on: the buttons are there when the callbacks are.
 * The links line (the official App Store and Google Play badges) also carries the privacy
 * policy, which covers the web version too.
 */
@OptIn(ExperimentalTestApi::class)
class AiAssistantEntryPointsUiTest {

    @Test
    fun chatAndRulesAreShownByDefault() = runComposeUiTest {
        val viewModel = GameViewModel()
        try {
            setContent { ChessApp(viewModel = viewModel) }

            onNodeWithTag("open_chat_button").assertExists()
            onNodeWithTag("open_rules_button").assertExists()
            onNodeWithTag("mobile_app_links").assertDoesNotExist()
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun webConfigurationHidesChatKeepsRulesAndShowsTheStoreLinks() = runComposeUiTest {
        val viewModel = GameViewModel()
        try {
            setContent {
                ChessApp(
                    viewModel = viewModel,
                    onOpenRules = {},
                    onOpenChat = null,
                    belowBoard = { MobileAppLinks() },
                )
            }

            onNodeWithTag("open_chat_button").assertDoesNotExist()
            onNodeWithTag("open_rules_button").assertExists()
            onNodeWithTag("open_settings_button").assertExists()
            onNodeWithTag("mobile_app_links").assertIsDisplayed()
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun nullCallbacksHideChatAndRulesAndTheSlotShowsTheStoreLinks() = runComposeUiTest {
        val viewModel = GameViewModel()
        try {
            setContent {
                ChessApp(
                    viewModel = viewModel,
                    onOpenRules = null,
                    onOpenChat = null,
                    belowBoard = { MobileAppLinks() },
                )
            }

            onNodeWithTag("open_chat_button").assertDoesNotExist()
            onNodeWithTag("open_rules_button").assertDoesNotExist()
            // Settings and History are not AI surfaces and must survive the web configuration.
            onNodeWithTag("open_settings_button").assertExists()
            onNodeWithTag("open_history_button").assertExists()
            onNodeWithTag("mobile_app_links").assertIsDisplayed()
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun theStoreBadgesOpenTheirStoresAndTheLineAlsoLinksToThePrivacyPolicy() = runComposeUiTest {
        val opened = mutableListOf<String>()
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) { MobileAppLinks() }
        }

        // The badges are the stores' artwork, named by their own wording, Apple's first.
        onNodeWithTag("app_store_badge").assertContentDescriptionEquals("Download on the App Store").performClick()
        onNodeWithTag("google_play_badge").assertContentDescriptionEquals("Get it on Google Play").performClick()
        assertEquals(listOf(APP_STORE_URL, GOOGLE_PLAY_URL), opened)
        assertTrue(
            onNodeWithTag("app_store_badge").getUnclippedBoundsInRoot().left <
                onNodeWithTag("google_play_badge").getUnclippedBoundsInRoot().left,
            "Apple asks for the App Store badge to lead the lineup",
        )

        // Both badges at the same height, which is Apple's 40 px minimum (Google Play's may not be
        // smaller than the other stores' badges).
        listOf("app_store_badge", "google_play_badge").forEach { tag ->
            onNodeWithTag(tag).assertHeightIsEqualTo(StoreBadgeHeight)
        }

        val text = onNodeWithTag("privacy_policy_link", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].single()
        val links = text.getLinkAnnotations(0, text.length)
            // The label uses a no-break space so the line never wraps inside the link.
            .map { text.substring(it.start, it.end).replace('\u00A0', ' ') to (it.item as LinkAnnotation.Url).url }
        assertEquals(listOf("Privacy policy" to PRIVACY_POLICY_URL), links)
    }
}
