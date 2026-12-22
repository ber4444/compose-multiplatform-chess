package com.example.myapplication

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * An [OpponentMoveChooser] plays the engine side; the engine only moves when the chooser declines,
 * fails or is wrong. Opening as Black makes White the engine side, so the first move is the
 * chooser's.
 */
class OpponentMoveChooserTest {
    private class RecordingEngine : ChessEngine {
        val asked = CompletableDeferred<String>()
        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult? {
            asked.complete(fen)
            return BestMoveResult("d2d4", evaluationCp = null)
        }
        override fun close() {}
    }

    private class Chooser(private val answer: suspend (List<String>) -> String?) : OpponentMoveChooser {
        override val name = "Test opponent"
        val histories = mutableListOf<List<String>>()
        override suspend fun chooseMove(fenHistory: List<String>): String? {
            histories += fenHistory
            return answer(fenHistory)
        }
    }

    private val viewModel = GameViewModel()

    @AfterTest
    fun tearDown() = viewModel.close()

    private fun onRealTime(block: suspend () -> Unit) =
        kotlinx.coroutines.test.runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun firstMove(): String {
        withTimeout(TIMEOUT_MS) { while (viewModel.gameState.value.moveHistory.isEmpty()) delay(10) }
        return viewModel.gameState.value.moveHistory.first().uci
    }

    private suspend fun open(chooser: OpponentMoveChooser, engine: RecordingEngine): String {
        viewModel.setOpponentMoveChooser(chooser)
        viewModel.attachEngine(engine)
        viewModel.playerSide = Set.BLACK
        return firstMove()
    }

    @Test
    fun chooserPlaysTheEngineSideAndTheEngineIsNotAsked() = onRealTime {
        val chooser = Chooser { "e2e4" }
        val engine = RecordingEngine()
        assertEquals("e2e4", open(chooser, engine))
        assertFalse(engine.asked.isCompleted, "the engine moved although the chooser answered")
        assertEquals(listOf(FenConverter.STARTING_FEN), chooser.histories.single())
        assertEquals("Test opponent", viewModel.opponentName)
    }

    @Test
    fun declinedIllegalOrFailedChoicesFallBackToTheEngine() {
        for (answer in listOf<suspend (List<String>) -> String?>({ null }, { "e2e5" }, { "zz" }, { error("model crashed") })) {
            val vm = GameViewModel()
            try {
                kotlinx.coroutines.test.runTest {
                    withContext(Dispatchers.Default) {
                        val engine = RecordingEngine()
                        vm.setOpponentMoveChooser(Chooser(answer))
                        vm.attachEngine(engine)
                        vm.playerSide = Set.BLACK
                        withTimeout(TIMEOUT_MS) { engine.asked.await() }
                        withTimeout(TIMEOUT_MS) { while (vm.gameState.value.moveHistory.isEmpty()) delay(10) }
                        assertEquals("d2d4", vm.gameState.value.moveHistory.first().uci)
                    }
                }
            } finally {
                vm.close()
            }
        }
    }

    /** Stands in for the JVM's `UnsatisfiedLinkError`/`NoClassDefFoundError`: an `Error`, not an `Exception`. */
    private class NativeLoadFailure : Error("native library failed to load")

    @Test
    fun anErrorThrownByTheChooserFallsBackInsteadOfStallingTheGame() {
        // The regression: only `Exception` was caught, so when ONNX Runtime's native library failed
        // to load, Maia's `UnsatisfiedLinkError` killed the engine-move coroutine and the engine side
        // never moved again. Every non-cancellation throwable must fall back like a declined move.
        for (failure in listOf<() -> Throwable>({ NativeLoadFailure() }, { NotImplementedError("no runtime") })) {
            val vm = GameViewModel()
            try {
                kotlinx.coroutines.test.runTest {
                    withContext(Dispatchers.Default) {
                        val engine = RecordingEngine()
                        val chooser = Chooser { throw failure() }
                        vm.setOpponentMoveChooser(chooser)
                        vm.attachEngine(engine)
                        vm.playerSide = Set.BLACK
                        withTimeout(TIMEOUT_MS) { while (vm.gameState.value.moveHistory.isEmpty()) delay(10) }
                        assertEquals("d2d4", vm.gameState.value.moveHistory.first().uci)
                        assertEquals(1, chooser.histories.size, "the chooser was not asked first")
                    }
                }
            } finally {
                vm.close()
            }
        }
    }

    @Test
    fun clearingTheChooserRestoresTheEngineAndItsName() = onRealTime {
        viewModel.setOpponentMoveChooser(Chooser { "e2e4" })
        viewModel.setOpponentMoveChooser(null)
        val engine = RecordingEngine()
        viewModel.attachEngine(engine)
        assertEquals("Stockfish", viewModel.opponentName)
        viewModel.playerSide = Set.BLACK
        withTimeout(TIMEOUT_MS) { engine.asked.await() }
        assertTrue(firstMove() == "d2d4")
    }

    /**
     * Answers Black with e7e5 (+20) and White with Nf3 (+30), and evaluates every position at -150,
     * so the two sources of the player's score give different classes: e4 graded against `evaluate`
     * is a MISTAKE (30 - -150 = 180 cp lost), and against the reply search's score it is BEST
     * (30 - 20 = 10 cp).
     */
    private class EvaluatingEngine : ChessEngine {
        val evaluated = mutableListOf<String>()
        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult =
            if (" b " in fen) BestMoveResult("e7e5", evaluationCp = 20) else BestMoveResult("g1f3", evaluationCp = 30)
        override suspend fun evaluate(fen: String, thinkTimeMs: Long?): Int {
            evaluated += fen
            return -150
        }
        override fun close() {}
    }

    /** Plays e2e4 as White, lets the engine side reply, and returns the record the coach was handed. */
    private suspend fun coachedFirstMove(): MoveRecord {
        val coached = CompletableDeferred<MoveRecord>()
        viewModel.onMoveCoached = { _, record -> coached.complete(record) }
        val e2 = viewModel.gameState.value.positionsWhite.indexOf(Pair(6, 4))
        viewModel.playerMove(e2, Pair(4, 4))
        viewModel.animationEnd() // the player's animation: the engine side moves
        withTimeout(TIMEOUT_MS) {
            while (viewModel.gameState.value.moveHistory.size < 2 || viewModel.animState.value.pieceToAnimate == null) delay(10)
        }
        viewModel.animationEnd() // the reply's animation: idle analysis grades the player's move
        return withTimeout(TIMEOUT_MS) { coached.await() }
    }

    @Test
    fun theChoosersReplyStillLeavesThePlayersMoveAssessed() = onRealTime {
        // The regression: cpAfter used to come only from Stockfish's search for its reply, and
        // runIdleAnalysis skipped any move without it. With the chooser replying, every player move
        // went unassessed — no coach line and no move-quality colour on the board.
        val engine = EvaluatingEngine()
        viewModel.setOpponentMoveChooser(Chooser { "e7e5" })
        viewModel.attachEngine(engine)

        val record = coachedFirstMove()

        assertEquals("e2e4", record.uci)
        assertEquals(listOf(record.fenAfter), engine.evaluated, "the position after the player's move is the one graded")
        assertEquals(-150, record.cpAfter, "the score the assessment was graded against is saved with it")
        assertEquals(MoveClass.MISTAKE, record.assessment?.moveClass)
        assertEquals(record, viewModel.gameState.value.moveHistory.first(), "the assessment reached the game state")
    }

    @Test
    fun aScoreHarvestedFromTheEnginesReplyIsNotWhatTheMoveIsGradedAgainst() = onRealTime {
        // The reply search ran at the opponent's strength, so its score is only a fallback.
        val engine = EvaluatingEngine()
        viewModel.attachEngine(engine)

        val record = coachedFirstMove()

        assertEquals(listOf(record.fenAfter), engine.evaluated)
        assertEquals(-150, record.cpAfter)
        assertEquals(MoveClass.MISTAKE, record.assessment?.moveClass)
    }

    /** Records the strength and budget in force for every search; [analysisGate] holds the analysis open. */
    private class StrengthEngine(private val analysisGate: CompletableDeferred<Unit>? = null) : ChessEngine {
        data class Search(val kind: String, val strength: EngineDifficulty?, val thinkTimeMs: Long?)
        val searches = mutableListOf<Search>()
        val analysisStarted = CompletableDeferred<Unit>()
        var strength: EngineDifficulty? = null

        override suspend fun configure(difficulty: EngineDifficulty) {
            yield() // suspends like the real engines, so a cancelled restore would be lost
            strength = difficulty
        }

        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult {
            searches += Search(if (" b " in fen) "reply" else "best", strength, thinkTimeMs)
            return if (" b " in fen) BestMoveResult("e7e5", 20) else BestMoveResult("g1f3", 30)
        }

        override suspend fun evaluate(fen: String, thinkTimeMs: Long?): Int {
            searches += Search("played", strength, thinkTimeMs)
            analysisStarted.complete(Unit)
            // Like the JVM engine's blocking read, a search in flight does not stop on cancellation.
            withContext(NonCancellable) { analysisGate?.await() }
            return -150
        }

        override fun close() {}
    }

    @Test
    fun theMoveIsAssessedAtFullStrengthWhateverTheOpponentPlaysAt() = onRealTime {
        val engine = StrengthEngine()
        viewModel.setEngineDifficulty(EngineDifficulty.EASY)
        viewModel.attachEngine(engine)
        withTimeout(TIMEOUT_MS) { while (engine.strength != EngineDifficulty.EASY) delay(10) }

        coachedFirstMove()

        val budget = GameViewModel.ANALYSIS_THINK_TIME_MS
        assertEquals(EngineDifficulty.EASY, engine.searches.first { it.kind == "reply" }.strength)
        assertEquals(
            listOf(
                StrengthEngine.Search("played", EngineDifficulty.MAX, budget),
                StrengthEngine.Search("best", EngineDifficulty.MAX, budget),
            ),
            engine.searches.filter { it.kind != "reply" },
        )
        assertEquals(EngineDifficulty.EASY, engine.strength, "the opponent's strength is put back")
    }

    @Test
    fun movingDuringTheAnalysisDoesNotGetAFullStrengthReply() = onRealTime {
        val gate = CompletableDeferred<Unit>()
        val engine = StrengthEngine(gate)
        viewModel.setEngineDifficulty(EngineDifficulty.EASY)
        viewModel.attachEngine(engine)
        withTimeout(TIMEOUT_MS) { while (engine.strength != EngineDifficulty.EASY) delay(10) }

        val e2 = viewModel.gameState.value.positionsWhite.indexOf(Pair(6, 4))
        viewModel.playerMove(e2, Pair(4, 4))
        viewModel.animationEnd()
        withTimeout(TIMEOUT_MS) {
            while (viewModel.gameState.value.moveHistory.size < 2 || viewModel.animState.value.pieceToAnimate == null) delay(10)
        }
        viewModel.animationEnd()
        withTimeout(TIMEOUT_MS) { engine.analysisStarted.await() }

        val d2 = viewModel.gameState.value.positionsWhite.indexOf(Pair(6, 3))
        viewModel.playerMove(d2, Pair(4, 3))
        viewModel.animationEnd()
        delay(100)
        assertEquals(1, engine.searches.count { it.kind == "reply" }, "the reply waits for the analysis to let go")

        gate.complete(Unit)
        withTimeout(TIMEOUT_MS) { while (engine.searches.count { it.kind == "reply" } < 2) delay(10) }
        assertEquals(EngineDifficulty.EASY, engine.searches.last { it.kind == "reply" }.strength)
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
