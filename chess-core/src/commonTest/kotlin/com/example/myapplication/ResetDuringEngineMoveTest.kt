package com.example.myapplication

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Resetting while the opponent is thinking has to drop the move it is thinking about. That move
 * used to land on the new board, where it is White's turn, so it moved one of White's pieces: after
 * 1.e4 and a reset, Black's ...c5 put White's c-pawn on c5.
 */
class ResetDuringEngineMoveTest {

    /** Answers its first search only when the test says so. */
    private class SlowEngine(private val ignoresCancellation: Boolean = false) : ChessEngine {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<BestMoveResult?>()
        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult? {
            asked.complete(Unit)
            return if (ignoresCancellation) withContext(NonCancellable) { answer.await() } else answer.await()
        }
        override fun close() {}
    }

    private val viewModel = GameViewModel()

    @AfterTest
    fun tearDown() = viewModel.close()

    @Test
    fun theOldGamesReplyIsDropped() = resetWhileThinking(SlowEngine(), BestMoveResult("c7c5", evaluationCp = null))

    /** With no engine move the CPU player steps in, which must not happen for an abandoned game. */
    @Test
    fun theCpuFallbackDoesNotMoveEither() = resetWhileThinking(SlowEngine(ignoresCancellation = true), null)

    private fun resetWhileThinking(engine: SlowEngine, answer: BestMoveResult?) =
        // The view model runs engine turns on Dispatchers.Default, outside runTest's virtual clock.
        kotlinx.coroutines.test.runTest {
            withContext(Dispatchers.Default) {
                viewModel.attachEngine(engine)
                val e2 = viewModel.gameState.value.positionsWhite.indexOf(Pair(6, 4))
                viewModel.playerMove(e2, Pair(4, 4))
                viewModel.animationEnd()
                withTimeout(10_000) { engine.asked.await() }

                viewModel.resetGame()
                engine.answer.complete(answer)
                delay(250)

                assertEquals(FenConverter.STARTING_FEN, FenConverter.gameStateToFen(viewModel.gameState.value))
                assertNull(viewModel.animState.value.pieceToAnimate)
            }
        }
}
