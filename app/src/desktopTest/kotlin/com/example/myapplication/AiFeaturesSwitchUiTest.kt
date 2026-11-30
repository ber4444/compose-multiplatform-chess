package com.example.myapplication

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import com.example.myapplication.movecoach.MoveCoachManager
import com.example.myapplication.persistence.AppSettings
import com.example.myapplication.persistence.LocalAppSettings
import com.example.myapplication.persistence.MapSettings
import com.example.ondeviceai.createBundledRuleLookupTool
import com.example.ondeviceai.defaultRulesQaAnswerer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Settings → AI features. Off must take every AI entry point off the game screen, stop the coach at
 * the view model (not merely hide its panel), and leave the coach's own switch disabled but holding
 * its value. On must bring all of it back.
 */
@OptIn(ExperimentalTestApi::class)
class AiFeaturesSwitchUiTest {

    @Test
    fun switchingOffDisablesTheCoachSwitchAndKeepsItsValue() = runComposeUiTest {
        val appSettings = AppSettings(MapSettings())
        setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                SettingsScreen(onBack = {}, cloudAiFeatures = true, rulesModel = true)
            }
        }

        onNodeWithTag("settings_ai_features").performScrollTo().assertIsOn()
        onNodeWithTag("settings_ai_coach").performScrollTo().assertIsOn().assertIsEnabled()
        onNodeWithTag("settings_ai_features_note").assertExists()

        onNodeWithTag("settings_ai_features").performScrollTo().performClick()
        runOnIdle { assertFalse(appSettings.aiFeaturesEnabled.value) }
        onNodeWithTag("settings_ai_features").assertIsOff()
        onNodeWithTag("settings_ai_coach").performScrollTo().assertIsOff().assertIsNotEnabled()
        // Disabled means a tap changes nothing, and the stored coach value survives.
        onNodeWithTag("settings_ai_coach").performClick()
        runOnIdle { assertTrue(appSettings.aiCoachEnabled.value) }

        onNodeWithTag("settings_ai_features").performScrollTo().performClick()
        onNodeWithTag("settings_ai_coach").performScrollTo().assertIsOn().assertIsEnabled()
    }

    @Test
    fun offRemovesChatAndExplainAndStopsTheCoach() = runComposeUiTest {
        val viewModel = GameViewModel()
        val coach = MoveCoachManager(viewModel)
        val appSettings = AppSettings(MapSettings())
        // Rules survives the switch exactly where something can answer from the rulebook. Asked of
        // the platform rather than assumed, so the test holds whether or not desktop has one.
        val rulebookAnswers = defaultRulesQaAnswerer(createBundledRuleLookupTool()) != null
        try {
            setContent { AppRoot(viewModel = viewModel, settings = appSettings, moveCoachManager = coach) }

            onNodeWithTag("open_chat_button").assertExists()
            onNodeWithTag("move_coach_explain_toggle").assertExists()
            // With AI on, Rules is offered even without an answerer; its screen says it is unavailable.
            onNodeWithTag("open_rules_button").assertExists()
            runOnIdle { assertTrue(viewModel.aiCoachEnabled) }

            runOnIdle { appSettings.setAiFeaturesEnabled(false) }
            waitForIdle()

            onNodeWithTag("open_chat_button").assertDoesNotExist()
            onNodeWithTag("move_coach_explain_toggle").assertDoesNotExist()
            // Off leaves Rules only where the rulebook can answer.
            if (rulebookAnswers) {
                onNodeWithTag("open_rules_button").assertExists()
            } else {
                onNodeWithTag("open_rules_button").assertDoesNotExist()
            }
            // Settings and History are not AI features.
            onNodeWithTag("open_settings_button").assertExists()
            onNodeWithTag("open_history_button").assertExists()
            runOnIdle {
                assertFalse(viewModel.aiCoachEnabled)
                // The coach's own switch is untouched; only the combination is off.
                assertEquals(true, appSettings.aiCoachEnabled.value)
            }

            runOnIdle { appSettings.setAiFeaturesEnabled(true) }
            waitForIdle()
            onNodeWithTag("open_chat_button").assertExists()
            onNodeWithTag("move_coach_explain_toggle").assertExists()
            runOnIdle { assertTrue(viewModel.aiCoachEnabled) }
        } finally {
            viewModel.close()
        }
    }
}
