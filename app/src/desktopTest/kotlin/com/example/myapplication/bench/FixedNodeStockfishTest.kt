package com.example.myapplication.bench

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the two properties [GoldenFactsExport] relies on. Skipped without a system Stockfish; CI's
 * desktop jobs install one for the perft cross-check.
 */
class FixedNodeStockfishTest {

    private fun startedOrNull(): FixedNodeStockfish? {
        val engine = FixedNodeStockfish(nodes = 30_000)
        if (engine.start()) return engine
        println("SKIPPED: no Stockfish binary")
        return null
    }

    /**
     * A golden case's facts must not depend on the cases searched before it. Without a cleared hash
     * table, a repeated search starts from the first one's entries and gets further.
     */
    @Test
    fun aSearchDoesNotDependOnTheSearchesBeforeIt() = runBlocking {
        val engine = startedOrNull() ?: return@runBlocking
        try {
            val first = engine.getBestMove(ITALIAN)
            val firstEval = engine.evaluate(SICILIAN)
            engine.getBestMove(START)
            assertEquals(first, engine.getBestMove(ITALIAN))
            assertEquals(firstEval, engine.evaluate(SICILIAN))
        } finally {
            engine.close()
        }
    }

    /** `MoveAssessor` expects White-perspective scores, as `BaseStockfishEngine` returns them. */
    @Test
    fun scoresAreFromWhitesPerspective() = runBlocking {
        val engine = startedOrNull() ?: return@runBlocking
        try {
            val blackToMove = assertNotNull(engine.evaluate(WHITE_UP_A_QUEEN_BLACK_TO_MOVE))
            assertTrue(blackToMove > 500, "White is a queen up, got $blackToMove")
            val whiteToMove = assertNotNull(engine.evaluate(WHITE_UP_A_QUEEN_WHITE_TO_MOVE))
            assertTrue(whiteToMove > 500, "White is a queen up, got $whiteToMove")
        } finally {
            engine.close()
        }
    }

    private companion object {
        const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        const val ITALIAN = "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 3 3"
        const val SICILIAN = "rnbqkbnr/pp1ppppp/8/2p5/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 1 2"
        const val WHITE_UP_A_QUEEN_BLACK_TO_MOVE = "4k3/8/8/8/8/8/8/3QK3 b - - 0 1"
        const val WHITE_UP_A_QUEEN_WHITE_TO_MOVE = "4k3/8/8/8/8/8/8/3QK3 w - - 0 1"
    }
}
