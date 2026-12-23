package com.example.myapplication.persistence

import com.example.myapplication.BestMoveResult
import com.example.myapplication.ChessEngine
import com.example.myapplication.EngineDifficulty
import com.example.myapplication.FenConverter
import com.example.myapplication.GameViewModel
import com.example.myapplication.MoveClass
import com.example.myapplication.MoveRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Regression coverage for two bugs found while making the backfiller playerSide-aware for B6 habit
 * aggregation:
 *  - it only ever looked at even-index (White's) plies, so a BLACK-side game was backfilled against
 *    the *engine's* moves instead of the player's;
 *  - its evaluate() fallback negated a value that [ChessEngine.evaluate] already returns from
 *    White's perspective, inverting every assessment that hit it.
 *
 * And for the engine it shares with the live game: saved moves are graded at full strength with the
 * live analysis's budget, and the opponent never plays at that strength.
 */
class GameHistoryBackfillerTest {

    /** Reports a fixed White-perspective eval for every position, and a fixed "best" reply. */
    private class FakeEngine(
        private val evalCp: Int,
        private val bestMoveUci: String = "e2e4",
        private val bestMoveCp: Int = evalCp,
    ) : ChessEngine {
        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?) = BestMoveResult(bestMoveUci, bestMoveCp)
        override suspend fun evaluate(fen: String, thinkTimeMs: Long?) = evalCp
        override fun close() {}
    }

    private data class Search(val fen: String, val strength: EngineDifficulty?, val thinkTimeMs: Long?)

    /**
     * Records the strength and budget in force for every search. The first evaluation of a saved
     * position waits for [evaluationGate], to hold a backfill search open.
     */
    private class StrengthEngine(
        private val evaluationGate: CompletableDeferred<Unit>? = null,
        private val evalCp: Int? = -150,
    ) : ChessEngine {
        @Volatile var strength: EngineDifficulty? = null
        @Volatile var searches = listOf<Search>()
        val evaluationStarted = CompletableDeferred<Unit>()

        override suspend fun configure(difficulty: EngineDifficulty) {
            yield() // suspends like the real engines, so a cancelled restore would be lost
            strength = difficulty
        }

        override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult {
            searches = searches + Search(fen, strength, thinkTimeMs)
            return if (" b " in fen) BestMoveResult("e7e5", 20) else BestMoveResult("g1f3", 30)
        }

        override suspend fun evaluate(fen: String, thinkTimeMs: Long?): Int? {
            searches = searches + Search(fen, strength, thinkTimeMs)
            evaluationStarted.complete(Unit)
            // Like the JVM engine's blocking read, a search in flight does not stop on cancellation.
            withContext(NonCancellable) { evaluationGate?.await() }
            return evalCp
        }

        override fun close() {}
    }

    private val viewModel = GameViewModel(initialEngineDifficulty = EngineDifficulty.EASY)

    @AfterTest
    fun tearDown() = viewModel.close()

    private fun onRealTime(block: suspend () -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun waitUntil(condition: suspend () -> Boolean) =
        withTimeout(TIMEOUT_MS) { while (!condition()) delay(10) }

    /** Attaches [engine] and returns once the opponent's setting has reached it and the lock is free. */
    private suspend fun attach(engine: ChessEngine) {
        val configured = CompletableDeferred<Unit>()
        viewModel.attachEngine(object : ChessEngine by engine {
            override suspend fun configure(difficulty: EngineDifficulty) {
                engine.configure(difficulty)
                configured.complete(Unit)
            }
        })
        withTimeout(TIMEOUT_MS) { configured.await() }
        waitUntil { viewModel.tryBackgroundSearch { _, _ -> } }
    }

    private fun playPawnTwoSquares(column: Int) {
        val pawn = viewModel.gameState.value.positionsWhite.indexOf(Pair(6, column))
        viewModel.playerMove(pawn, Pair(4, column))
    }

    private fun repositoryWithWhiteGame() = GameHistoryRepository(MapSettings()).apply {
        add(blackToMoveGame(playerSide = "WHITE", moverIsWhite = true))
    }

    private val fenAfterDFour = "rnbqkbnr/pppppppp/8/8/3P4/8/PPP1PPPP/RNBQKBNR b KQkq - 0 1"
    private val fenAfterDFourNf6 = "rnbqkb1r/pppppppp/5n2/8/3P4/8/PPP1PPPP/RNBQKBNR w KQkq - 2 2"

    private fun blackToMoveGame(playerSide: String, moverIsWhite: Boolean): SavedGame {
        // FenConverter.fenToGameState is called on both fenBefore and fenAfter during backfill (for
        // motif detection), so these have to be real, parseable FENs, not placeholders — a real
        // 1.d4 / 1.d4 Nf6 pair. The target ply (Nf6) is the one left unassessed; its index (and
        // therefore whether it's the "player's" move under the fix) is controlled by prefixing the
        // d4 ply as filler when the mover should be Black.
        val filler = MoveRecord(uci = "d2d4", san = "d4", fenAfter = fenAfterDFour, cpAfter = 500)
        val target = if (moverIsWhite) {
            MoveRecord(uci = "d2d4", san = "d4", fenAfter = fenAfterDFour)
        } else {
            MoveRecord(uci = "g8f6", san = "Nf6", fenAfter = fenAfterDFourNf6)
        }
        val records = if (moverIsWhite) listOf(target) else listOf(filler, target)
        return SavedGame(
            id = "1",
            savedAtEpochMillis = 0L,
            result = "1-0",
            white = "Player",
            black = "CPU",
            moveCount = records.size,
            pgn = "",
            moveRecords = records,
            playerSide = playerSide,
        )
    }

    @Test
    fun `a WHITE-side player game backfills the White ply`() = onRealTime {
        val repo = GameHistoryRepository(MapSettings())
        repo.add(blackToMoveGame(playerSide = "WHITE", moverIsWhite = true))
        attach(FakeEngine(evalCp = 100))
        val backfiller = GameHistoryBackfiller(repo, viewModel)

        backfiller.backfillNext()

        val updated = repo.games.value.single()
        val assessed = updated.moveRecords[0]
        assertNotNull(assessed.assessment)
    }

    @Test
    fun `a BLACK-side player game backfills the Black ply not Whites filler`() = onRealTime {
        val repo = GameHistoryRepository(MapSettings())
        repo.add(blackToMoveGame(playerSide = "BLACK", moverIsWhite = false))
        attach(FakeEngine(evalCp = 100))
        val backfiller = GameHistoryBackfiller(repo, viewModel)

        backfiller.backfillNext()

        val updated = repo.games.value.single()
        // The old rule picked the first even-index (White) ply with no assessment, full stop — on
        // this BLACK-side game that's ply 0, the engine's move, not the player's. The fix must pick
        // ply 1 (Black, the player) instead and leave ply 0 alone.
        assertEquals(null, updated.moveRecords[0].assessment)
        assertNotNull(updated.moveRecords[1].assessment)
    }

    @Test
    fun `the evaluate fallback is not double-negated`() = onRealTime {
        // cpAfter is absent, so the backfiller must fall back to engine.evaluate(fenAfter). A White
        // eval of +900 (crushing for White) played by White must not assess as a blunder.
        val repo = GameHistoryRepository(MapSettings())
        repo.add(blackToMoveGame(playerSide = "WHITE", moverIsWhite = true))
        attach(FakeEngine(evalCp = 900, bestMoveCp = 900))
        val backfiller = GameHistoryBackfiller(repo, viewModel)

        backfiller.backfillNext()

        val assessment = repo.games.value.single().moveRecords[0].assessment
        assertNotNull(assessment)
        assertEquals(MoveClass.BEST, assessment.moveClass)
    }

    @Test
    fun `a saved move is graded at full strength with the live analysis budget`() = onRealTime {
        val repo = repositoryWithWhiteGame()
        val engine = StrengthEngine()
        attach(engine)

        GameHistoryBackfiller(repo, viewModel).backfillNext()

        assertEquals(
            listOf(
                Search(fenAfterDFour, EngineDifficulty.MAX, ANALYSIS_BUDGET_MS),
                Search(FenConverter.STARTING_FEN, EngineDifficulty.MAX, ANALYSIS_BUDGET_MS),
            ),
            engine.searches,
        )
        assertEquals(EngineDifficulty.EASY, engine.strength, "the opponent's setting is put back")
        assertNotNull(repo.games.value.single().moveRecords[0].assessment)
    }

    @Test
    fun `a score harvested at the opponents strength is only the fallback`() = onRealTime {
        for ((evalCp, expected) in listOf(-150 to -150, null to 25)) {
            val repo = GameHistoryRepository(MapSettings())
            val game = blackToMoveGame(playerSide = "WHITE", moverIsWhite = true)
            repo.add(game.copy(moveRecords = game.moveRecords.map { it.copy(cpAfter = 25) }))
            attach(StrengthEngine(evalCp = evalCp))

            GameHistoryBackfiller(repo, viewModel).backfillNext()

            val record = repo.games.value.single().moveRecords[0]
            assertEquals(expected, record.assessment?.cpPlayed)
            assertEquals(expected, record.cpAfter)
        }
    }

    @Test
    fun `cancelling a backfill still puts the opponents setting back`() = onRealTime {
        val gate = CompletableDeferred<Unit>()
        val engine = StrengthEngine(gate)
        attach(engine)

        coroutineScope {
            val backfill = async { GameHistoryBackfiller(repositoryWithWhiteGame(), viewModel).backfillNext() }
            withTimeout(TIMEOUT_MS) { engine.evaluationStarted.await() }
            val strengthDuringSearch = engine.strength
            backfill.cancel()
            gate.complete(Unit)
            backfill.join()
            assertEquals(EngineDifficulty.MAX, strengthDuringSearch)
        }

        assertEquals(EngineDifficulty.EASY, engine.strength)
    }

    @Test
    fun `the opponent never replies at full strength during a backfill and waits for one search at most`() = onRealTime {
        val gate = CompletableDeferred<Unit>()
        val engine = StrengthEngine(gate)
        attach(engine)
        val repo = repositoryWithWhiteGame()
        fun replies() = engine.searches.filter { " b " in it.fen && it.fen != fenAfterDFour }

        coroutineScope {
            val backfill = async { GameHistoryBackfiller(repo, viewModel).backfillNext() }
            withTimeout(TIMEOUT_MS) { engine.evaluationStarted.await() }

            playPawnTwoSquares(column = 4)
            viewModel.animationEnd()
            delay(100)
            val earlyReplies = replies()
            gate.complete(Unit) // before asserting: a failure would otherwise hang on the held search
            backfill.await()
            assertEquals(emptyList(), earlyReplies, "the reply waits for the search in flight")
        }
        waitUntil { replies().isNotEmpty() }

        assertEquals(EngineDifficulty.EASY, replies().single().strength)
        // The backfill gave up its second search rather than make the opponent wait for that too.
        assertEquals(2, engine.searches.size)
        assertNull(repo.games.value.single().moveRecords[0].assessment)
    }

    @Test
    fun `no backfill search starts while the live game needs the engine`() = onRealTime {
        val engine = StrengthEngine()
        attach(engine)
        val backfiller = GameHistoryBackfiller(repositoryWithWhiteGame(), viewModel)

        playPawnTwoSquares(column = 4) // still animating, and the opponent is to move
        backfiller.backfillNext()

        assertEquals(emptyList(), engine.searches)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L

        /** `GameViewModel.ANALYSIS_THINK_TIME_MS`, which is internal to `:chess-core`. */
        const val ANALYSIS_BUDGET_MS = 500L
    }
}
