package com.example.myapplication

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Resetting while the opponent is thinking has to drop whatever it is thinking about. Its move used
 * to land on the new board, where it is White's turn, so it moved one of White's pieces: after 1.e4
 * and a reset, Black's ...c5 put White's c-pawn on c5. Its answer to a draw offer ended the new game.
 */
class ResetDuringEngineMoveTest {

    /** Answers only when the test says so: [move] for a search, [evalCp] for an evaluation. */
    private class SlowEngine(
        private val move: String? = null,
        private val evalCp: Int? = null,
        private val ignoresCancellation: Boolean = false,
    ) : ChessEngine {
        val asked = CompletableDeferred<Unit>()
        val mayAnswer = CompletableDeferred<Unit>()

        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult? {
            think()
            return move?.let { BestMoveResult(it, evaluationCp = null) }
        }

        override suspend fun evaluate(fen: String, thinkTimeMs: Long?): Int? {
            think()
            return evalCp
        }

        private suspend fun think() {
            asked.complete(Unit)
            if (ignoresCancellation) withContext(NonCancellable) { mayAnswer.await() } else mayAnswer.await()
        }

        override fun close() {}
    }

    @Test
    fun theOldGamesReplyIsDropped() = resetWhileThinking(SlowEngine(move = "c7c5")) { playE4() }

    /** With no engine move the CPU player steps in, which must not happen for an abandoned game. */
    @Test
    fun theCpuFallbackDoesNotMoveEither() =
        resetWhileThinking(SlowEngine(move = null, ignoresCancellation = true)) { playE4() }

    @Test
    fun anAcceptedDrawOfferDoesNotEndTheNewGame() =
        resetWhileThinking(SlowEngine(evalCp = 400)) { requestDrawOffer() }

    @Test
    fun aLateAnswerToADrawOfferIsDroppedToo() =
        resetWhileThinking(SlowEngine(evalCp = 400, ignoresCancellation = true)) { requestDrawOffer() }

    /** Black weighs a draw offer of its own before moving; making it used to bring the old game back. */
    @Test
    fun theOpponentsOwnDrawOfferIsDropped() = resetWhileThinking(
        SlowEngine(evalCp = 0, ignoresCancellation = true),
        FenConverter.fenToGameState("r3k3/p7/8/8/8/8/P7/R3K3 w - - 10 30"),
    ) {
        playerMove(gameState.value.positionsWhite.indexOf(Pair(7, 0)), Pair(7, 3))
        animationEnd()
    }

    /** The first offer is still pending, so dropping it for the second would leave the game stuck. */
    @Test
    fun offeringTwiceStillGetsAnAnswer() = runTest {
        withContext(Dispatchers.Default) {
            val viewModel = GameViewModel()
            try {
                val engine = SlowEngine(evalCp = 400)
                viewModel.attachEngine(engine)
                viewModel.requestDrawOffer()
                withTimeout(10_000) { engine.asked.await() }
                viewModel.requestDrawOffer()
                engine.mayAnswer.complete(Unit)
                delay(250)
                assertEquals(WinState.DRAW, viewModel.gameState.value.winState)
            } finally {
                viewModel.close()
            }
        }
    }

    private fun GameViewModel.playE4() {
        playerMove(gameState.value.positionsWhite.indexOf(Pair(6, 4)), Pair(4, 4))
        animationEnd()
    }

    private fun resetWhileThinking(
        engine: SlowEngine,
        game: GameUiState = GameUiState(),
        startThinking: GameViewModel.() -> Unit,
    ) = runTest {
        // The view model runs engine turns on Dispatchers.Default, outside runTest's virtual clock.
        withContext(Dispatchers.Default) {
            val viewModel = GameViewModel(game)
            try {
                viewModel.attachEngine(engine)
                viewModel.startThinking()
                withTimeout(10_000) { engine.asked.await() }

                viewModel.resetGame()
                engine.mayAnswer.complete(Unit)
                delay(250)

                val state = viewModel.gameState.value
                assertEquals(FenConverter.STARTING_FEN, FenConverter.gameStateToFen(state))
                assertEquals(WinState.NONE, state.winState)
                assertNull(state.drawOffer)
                assertNull(state.drawOfferDeclinedBy)
                assertNull(viewModel.animState.value.pieceToAnimate)
            } finally {
                viewModel.close()
            }
        }
    }
}
