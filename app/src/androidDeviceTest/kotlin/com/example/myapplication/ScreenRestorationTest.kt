package com.example.myapplication

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.myapplication.chat.ChatScreen
import com.example.myapplication.chat.ChatViewModel
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.SavedGame
import com.example.myapplication.rules.RulesQaScreen
import com.example.myapplication.rules.RulesQaStateHolder
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.DefaultPositionChat
import com.example.ondeviceai.DefaultRulesQaOrchestrator
import com.example.ondeviceai.RetrievalOnlyRulesQaAnswerer
import com.example.ondeviceai.createBundledRuleLookupTool
import com.russhwolf.settings.SharedPreferencesSettings
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ScreenRestorationTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun unsentChatDraftSurvivesRestoration(): Unit = with(rule) {
        val model = ChatViewModel(DefaultPositionChat(client = null) { AiContextSnapshot() })
        try {
            val restoration = StateRestorationTester(rule)
            restoration.setContent { ChatScreen(model, GameUiState(), onBack = {}) }
            onNodeWithTag("chat_input").performTextInput("Why is my bishop pinned?")
            restoration.emulateSavedInstanceStateRestore()
            onNodeWithTag("chat_input").assertTextEquals("Ask about the position", "Why is my bishop pinned?")
        } finally {
            model.close()
        }
    }

    @Test
    fun rulesQuestionSurvivesRestoration(): Unit = with(rule) {
        val lookup = createBundledRuleLookupTool()
        val holder = RulesQaStateHolder(DefaultRulesQaOrchestrator(RetrievalOnlyRulesQaAnswerer(lookup), lookup) { AiContextSnapshot() })
        val restoration = StateRestorationTester(rule)
        restoration.setContent { RulesQaScreen(holder, onBack = {}) }
        onNodeWithTag("rules_question_input").performTextInput("When is en passant legal?")
        restoration.emulateSavedInstanceStateRestore()
        onNodeWithTag("rules_question_input").assertTextEquals("Rules question", "When is en passant legal?")
    }

    @Test
    fun selectedHistoryGameSurvivesRestoration(): Unit = with(rule) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val history = GameHistoryRepository(SharedPreferencesSettings(context.getSharedPreferences(
            "restoration-${System.nanoTime()}", android.content.Context.MODE_PRIVATE,
        )))
        history.add(SavedGame("one", 1L, "1-0", "You", "CPU", 1, "1. e4 1-0"))
        val restoration = StateRestorationTester(rule)
        restoration.setContent { GameHistoryScreen(history, onBack = {}) }
        onNodeWithTag("history_view_one").performClick()
        onNodeWithTag("history_detail_pgn").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        onNodeWithTag("history_detail_pgn").assertExists()
    }
}
