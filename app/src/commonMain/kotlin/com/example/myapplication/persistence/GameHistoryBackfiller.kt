package com.example.myapplication.persistence

import co.touchlab.kermit.Logger
import com.example.myapplication.BestMoveResult
import com.example.myapplication.FenConverter
import com.example.myapplication.GameUiState
import com.example.myapplication.GameViewModel
import com.example.myapplication.MotifDetector
import com.example.myapplication.MoveAssessor
import com.example.myapplication.SanConverter
import com.example.myapplication.UciMoveConverter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.example.myapplication.Set
import com.example.myapplication.MoveRecord

/**
 * Iterates over stored historical games in [GameHistoryRepository] and annotates the player's
 * unassessed moves in the background, on the engine attached to [viewModel]. That engine also plays the
 * live opponent, so every search goes through [GameViewModel.tryBackgroundSearch], never straight to it.
 *
 * Which plies are the player's follows [SavedGame.playerSide], the same rule
 * `GameViewModel.runIdleAnalysis` applies live: even-index plies are White's, and the player is
 * White only when the saved game says so. Games saved before that field existed default to
 * `"WHITE"`, which was the only side selectable at the time.
 */
class GameHistoryBackfiller(
    private val repository: GameHistoryRepository,
    private val viewModel: GameViewModel,
) {
    private val logger = Logger.withTag("GameHistoryBackfiller")
    private val scope = CoroutineScope(Dispatchers.Default)
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            while (isActive) {
                try {
                    backfillNext()
                } catch (e: Exception) {
                    logger.w(e) { "Backfill iteration failed" }
                }
                delay(2000) // Poll gently
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** `internal` rather than `private` so `GameHistoryBackfillerTest` can drive one iteration directly instead of racing the real `start()`/`delay` loop. */
    internal suspend fun backfillNext() {
        val games = repository.games.value
        for (game in games) {
            val playerIsWhite = game.playerSide != "BLACK"
            val unassessedIndex = game.moveRecords.indexOfFirst { record ->
                // The player's moves only, and only those lacking an assessment.
                val isPlayerMove = (game.moveRecords.indexOf(record) % 2 == 0) == playerIsWhite
                isPlayerMove && record.assessment == null
            }

            if (unassessedIndex != -1) {
                logger.i { "Backfilling assessment for game ${game.id} ply $unassessedIndex" }
                val record = game.moveRecords[unassessedIndex]
                val moverIsWhite = unassessedIndex % 2 == 0

                // Graded like the live analysis: full strength, fixed budget. `cpAfter` may come from
                // Stockfish's search for its reply, at the opponent's strength, so it is only the
                // fallback. Each search borrows the engine separately, so the opponent never waits
                // for more than one. A refusal means the game needs the engine: retry next poll.
                //
                // evaluate() already normalizes to White's perspective (UciEvaluation
                // .toWhitePerspective, applied by every transport), so it must not be negated here.
                var evaluatedCp: Int? = null
                if (!viewModel.tryBackgroundSearch { engine, thinkTimeMs ->
                        evaluatedCp = engine.evaluate(record.fenAfter, thinkTimeMs)
                    }
                ) return
                val cpPlayed = evaluatedCp ?: record.cpAfter ?: return

                val fenBefore = if (unassessedIndex == 0) {
                    FenConverter.gameStateToFen(GameUiState())
                } else {
                    game.moveRecords[unassessedIndex - 1].fenAfter
                }
                // One search does both jobs, as runIdleAnalysis already does for live games: the
                // score it reports *is* the eval of the best move, and its UCI is what the coach
                // needs to name the alternative. This used to call evaluate(), which answers the
                // first question and discards the second — so a backfilled game could never offer a
                // "X was stronger" line, and the difference was invisible because the assessment
                // otherwise looked complete.
                var bestMoveResult: BestMoveResult? = null
                if (!viewModel.tryBackgroundSearch { engine, thinkTimeMs ->
                        bestMoveResult = engine.getBestMove(fenBefore, thinkTimeMs)
                    }
                ) return
                var bestCp = bestMoveResult?.evaluationCp
                if (bestCp == null && !viewModel.tryBackgroundSearch { engine, thinkTimeMs ->
                        bestCp = engine.evaluate(fenBefore, thinkTimeMs)
                    }
                ) return
                val cpBest = bestCp ?: return
                val bestMoveUci = bestMoveResult?.uci

                val moveAppFormat = UciMoveConverter.uciMoveToAppMove(record.uci, emptyList())
                val detected = if (moveAppFormat != null) {
                    val stateBefore = FenConverter.fenToGameState(fenBefore)
                    val stateAfter = FenConverter.fenToGameState(record.fenAfter)
                    MotifDetector.detectDetailed(
                        stateBefore = stateBefore,
                        stateAfter = stateAfter,
                        movingSide = if (moverIsWhite) Set.WHITE else Set.BLACK,
                        toSquare = moveAppFormat.position,
                        fromSquare = UciMoveConverter.parseUciMove(record.uci).first,
                        promoted = record.uci.length > 4,
                        previousToSquare = game.moveRecords.getOrNull(unassessedIndex - 1)
                            ?.let { UciMoveConverter.parseUciMove(it.uci).second },
                    )
                } else MotifDetector.Detected(emptyList(), emptyMap())

                val assessment = MoveAssessor.assessMove(
                    mover = if (moverIsWhite) Set.WHITE else Set.BLACK,
                    cpBefore = cpBest,
                    cpPlayed = cpPlayed,
                    cpBest = cpBest,
                    motifs = detected.motifs,
                    motifDetails = detected.details,
                    bestMoveUci = bestMoveUci,
                    bestMoveSan = bestMoveUci
                        ?.takeIf { it != record.uci }
                        ?.let { SanConverter.sanForUci(FenConverter.fenToGameState(fenBefore), it) },
                )

                val updatedRecords = game.moveRecords.toMutableList()
                updatedRecords[unassessedIndex] = record.copy(cpAfter = cpPlayed, assessment = assessment)
                
                val updatedGame = game.copy(moveRecords = updatedRecords)
                repository.update(updatedGame)
                return // Only do one per iteration to avoid starving the CPU
            }
        }
    }
}
