package com.example.myapplication

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.example.coachapi.ChatStreamEvent
import com.example.coachapi.PositionChatRequest
import com.example.myapplication.chat.ChatScreen
import com.example.myapplication.chat.ChatViewModel
import com.example.myapplication.explorer.HumanMoveExplorer
import com.example.myapplication.explorer.HumanMovesPanel
import com.example.myapplication.explorer.RatingBand
import com.example.myapplication.movecoach.MoveCoachManager
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.MapSettings
import com.example.myapplication.persistence.SavedGame
import com.example.ondeviceai.PositionChat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

@OptIn(ExperimentalTestApi::class)
class AdaptiveStateUiTest {
    @Test
    fun explainModeIsDisarmedIfThePositionChangesWhileGameIsAbsent() = runComposeUiTest {
        val vm = GameViewModel(initialShow3D = false)
        vm.attachEngine(object : ChessEngine {
            override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult? =
                kotlinx.coroutines.awaitCancellation()
            override fun close() = Unit
        })
        val coach = MoveCoachManager(vm)
        try {
            val restoration = SavedUiRestoration(this)
            restoration.setContent {
                CompositionLocalProvider(LocalMoveCoachManager provides coach) {
                    GameScreen(WindowWidthSizeClass.Expanded, vm)
                }
            }
            onNodeWithTag("move_coach_explain_toggle").performClick()
            onNodeWithTag("move_coach_explain_toggle").assertTextEquals("Cancel Explain")
            restoration.emulateSaveAndRestore {
                vm.playerMove(vm.gameState.value.positionsWhite.indexOf(6 to 4), 4 to 4)
            }
            onNodeWithTag("move_coach_explain_toggle").assertTextEquals("Explain")
        } finally {
            coach.close()
            vm.close()
        }
    }

    @Test
    fun restoredChatKeepsTheReadersScrollPosition() = runComposeUiTest {
        val vm = ChatViewModel(object : PositionChat {
            override fun stream(request: PositionChatRequest) = flow {
                emit(ChatStreamEvent(ChatStreamEvent.TYPE_FALLBACK, "Answer"))
            }
            override fun close() = Unit
        }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        try {
            repeat(20) { vm.send(GameUiState(), "Question $it") }
            val restoration = SavedUiRestoration(this)
            restoration.setContent { ChatScreen(vm, GameUiState(), onBack = {}) }
            onNodeWithTag("chat_transcript").performScrollToIndex(0)
            restoration.emulateSaveAndRestore()
            onNodeWithText("Question 0").assertExists()
        } finally {
            vm.close()
        }
    }

    @Test
    fun chatDraftSurvivesRestoration() = runComposeUiTest {
        val vm = ChatViewModel(object : PositionChat {
            override fun stream(request: PositionChatRequest) = emptyFlow<ChatStreamEvent>()
            override fun close() = Unit
        })
        try {
            val restoration = SavedUiRestoration(this)
            restoration.setContent { ChatScreen(vm, GameUiState(), onBack = {}) }
            onNodeWithTag("chat_input").performTextInput("Why is the center important?")
            restoration.emulateSaveAndRestore()
            onNodeWithTag("chat_input").assertTextContains("Why is the center important?")
        } finally {
            vm.close()
        }
    }

    @Test
    fun historySelectionAndReviewPositionSurviveRestoration() = runComposeUiTest {
        val records = listOf(
            MoveRecord("e2e4", "e4", FenConverter.gameStateToFen(GameUiState())),
            MoveRecord("e7e5", "e5", FenConverter.gameStateToFen(GameUiState())),
        )
        val history = GameHistoryRepository(MapSettings()).apply {
            add(game("review").copy(moveRecords = records))
        }
        val explorer = HumanMoveExplorer(lichess = null, maia = null, lichessToken = { null })
        val restoration = SavedUiRestoration(this)
        restoration.setContent {
            GameHistoryScreen(history, onBack = {}, humanMoves = explorer)
        }
        onNodeWithTag("history_view_review").performClick()
        onNodeWithTag("human_moves_next").performClick()
        restoration.emulateSaveAndRestore()
        onNodeWithTag("history_detail_pgn").assertExists()
        onNodeWithTag("human_moves_position").assertTextContains("1… played e5")
    }

    @Test
    fun reviewBandSurvivesRestoration() = runComposeUiTest {
        val restoration = SavedUiRestoration(this)
        val records = listOf(MoveRecord("e2e4", "e4", FenConverter.gameStateToFen(GameUiState())))
        val explorer = HumanMoveExplorer(lichess = null, maia = null, lichessToken = { null })
        restoration.setContent { HumanMovesPanel(records, explorer, RatingBand.R1400) }
        onNodeWithTag("human_moves_band_R1800").performClick()
        restoration.emulateSaveAndRestore()
        val selected = onNodeWithTag("human_moves_band_R1800").fetchSemanticsNode()
        assertTrue(selected.config[androidx.compose.ui.semantics.SemanticsProperties.Selected])
    }

    @Test
    fun wideHistoryUsesColumnsAndCompactHistoryUsesRows() = runComposeUiTest {
        val history = GameHistoryRepository(MapSettings()).apply {
            add(game("second"))
            add(game("first"))
        }
        var width by mutableStateOf(1000.dp)
        setContent {
            Box(Modifier.requiredSize(width, 700.dp)) { GameHistoryScreen(history, onBack = {}) }
        }
        val first = onNodeWithTag("history_row_first").fetchSemanticsNode().boundsInRoot
        val second = onNodeWithTag("history_row_second").fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, second.top, "Wide windows put game cards beside one another")
        assertTrue(second.left >= first.right)
        runOnIdle { width = 400.dp }
        val compactFirst = onNodeWithTag("history_row_first").fetchSemanticsNode().boundsInRoot
        val compactSecond = onNodeWithTag("history_row_second").fetchSemanticsNode().boundsInRoot
        assertTrue(compactSecond.top >= compactFirst.bottom)
    }

    private fun game(id: String) = SavedGame(id, 1, "1-0", "You", "Computer", 1, "1. e4 1-0")

    @Test
    fun historyFormFactorScreenshots() = runDesktopComposeUiTest(width = 1200, height = 1000) {
        val history = GameHistoryRepository(MapSettings()).apply {
            repeat(6) { add(game("game-$it")) }
        }
        var frame by mutableStateOf(DpSize(400.dp, 760.dp))
        setContent {
            Box(Modifier.requiredSize(frame).testTag("history_frame")) {
                GameHistoryScreen(history, onBack = {})
            }
        }
        val sizes = listOf(
            "phone" to DpSize(400.dp, 760.dp),
            "foldable" to DpSize(700.dp, 700.dp),
            "tablet" to DpSize(1000.dp, 760.dp),
            "desktop" to DpSize(1100.dp, 850.dp),
        )
        val output = File("build/reports/adaptive-ui").apply { mkdirs() }
        for ((name, size) in sizes) {
            runOnIdle { frame = size }
            val bitmap = onNodeWithTag("history_frame").captureToImage()
            Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
                image.encodeToData(EncodedImageFormat.PNG)!!.use { png ->
                    File(output, "history-$name.png").writeBytes(png.bytes)
                }
            }
        }
    }
}

/** Recreates composition with its saved registry; Skiko's StateRestorationTester is unimplemented. */
@OptIn(ExperimentalTestApi::class)
private class SavedUiRestoration(private val test: ComposeUiTest) {
    private var registry by mutableStateOf(
        SaveableStateRegistry(null) { true },
    )
    private var visible by mutableStateOf(true)

    fun setContent(content: @Composable () -> Unit) {
        test.setContent {
            if (visible) {
                CompositionLocalProvider(
                    LocalSaveableStateRegistry provides registry,
                    content = content,
                )
            }
        }
    }

    fun emulateSaveAndRestore(whileAbsent: () -> Unit = {}) {
        var saved: Map<String, List<Any?>> = emptyMap()
        test.runOnIdle {
            saved = registry.performSave()
            visible = false
        }
        test.waitForIdle()
        test.runOnIdle {
            whileAbsent()
            registry = SaveableStateRegistry(saved) { true }
            visible = true
        }
        test.waitForIdle()
    }
}
