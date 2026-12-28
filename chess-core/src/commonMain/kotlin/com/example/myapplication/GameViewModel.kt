package com.example.myapplication

import co.touchlab.kermit.Logger
import com.example.myapplication.GameSnapshotMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class GameViewModel(
    gameState: GameUiState = GameUiState(),
    private val snapshotSink: GameSnapshotSink? = null,
    initialShow3D: Boolean = true,
    initialEngineDifficulty: EngineDifficulty = EngineDifficulty.MEDIUM,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _gameState: MutableStateFlow<GameUiState> = MutableStateFlow(gameState)
    val gameState: StateFlow<GameUiState> = _gameState.asStateFlow()

    init {
        if (_gameState.value.winState == WinState.NONE) {
            _gameState.value = applyDrawConditions(applyWinConditions(_gameState.value))
        }
    }

    private val _animState: MutableStateFlow<PieceAnimationState> = MutableStateFlow(PieceAnimationState())
    val animState: StateFlow<PieceAnimationState> = _animState.asStateFlow()

    // Seeded from the persisted AppSettings.board3DEnabled at construction (entry points pass it in).
    // GameScreen re-runs its 3D entry/teardown choreography whenever AppSettings.board3DEnabled flips.
    private val _viewState = MutableStateFlow(ViewState(show3D = initialShow3D))
    val viewState: StateFlow<ViewState> = _viewState

    private val _hintSquares = MutableStateFlow<List<Pair<Int, Int>>>(emptyList())
    val hintSquares: StateFlow<List<Pair<Int, Int>>> = _hintSquares
    private var hintJob: Job? = null
    private var hintUsedOnCurrentTurn: Boolean = false

    /**
     * Guards the engine's *global* skill level, which is process-wide state on a single UCI
     * process: `setoption name Skill Level` applies to every subsequent search, not to one call.
     * `BaseStockfishEngine`'s own mutex serializes individual UCI exchanges but knows nothing about
     * this, so without the lock a hint (which raises the engine to HARD) overlapping the idle
     * analysis makes `evaluatePositionCp` return a full-strength evaluation that is then compared
     * against a weak-engine move — producing the wrong quality bracket on the coached move.
     *
     * The opponent's own searches (its move and its draw decisions) take it too: a hint, the idle
     * analysis and [tryBackgroundSearch] all raise the engine, and a player who moves while one is
     * running would otherwise get a full-strength reply.
     */
    private val engineStrengthMutex = Mutex()

    /**
     * Runs [block] with the engine at [strength], then puts the opponent's setting back.
     *
     * NonCancellable is load-bearing. Hints and analyses are cancelled routinely (a second tap, the
     * player's next move), and `ChessEngine.configure` is a *suspend* function: in a cancelled
     * coroutine it throws CancellationException at its first suspension point, so the restore would
     * never reach Stockfish. A player on Easy would then silently face that strength for the rest of
     * the game, with no error and nothing in the UI to explain it.
     */
    private suspend fun <T> withEngineStrength(
        engine: ChessEngine,
        strength: EngineDifficulty,
        block: suspend () -> T,
    ): T = engineStrengthMutex.withLock { atStrengthLocked(engine, strength, block) }

    /** [withEngineStrength] for a caller that already holds [engineStrengthMutex]. */
    private suspend fun <T> atStrengthLocked(
        engine: ChessEngine,
        strength: EngineDifficulty,
        block: suspend () -> T,
    ): T = try {
        engine.configure(strength)
        block()
    } finally {
        withContext(NonCancellable) { engine.configure(engineDifficulty) }
    }

    /**
     * Lends the attached engine to background work (grading saved games) for **one** search, at the
     * strength and with the per-search budget the live analysis uses, then puts the opponent's
     * setting back. Returns false without calling [search] when there is no engine or the game needs
     * it: a search is running or waiting, the opponent is to move, or a move is still animating.
     * Try again later.
     *
     * It never queues for the engine, and callers should run one search per call. The player can
     * still move while that search runs, and the opponent then waits for it to finish. A single
     * 500 ms search fits inside the move's own animation; two in a row would not.
     */
    suspend fun tryBackgroundSearch(
        search: suspend (engine: ChessEngine, thinkTimeMs: Long) -> Unit,
    ): Boolean {
        if (!engineStrengthMutex.tryLock()) return false
        try {
            val engine = chessEngine ?: return false
            if (gameNeedsEngine()) return false
            atStrengthLocked(engine, EngineDifficulty.MAX) { search(engine, ANALYSIS_THINK_TIME_MS) }
            return true
        } finally {
            engineStrengthMutex.unlock()
        }
    }

    private fun gameNeedsEngine(): Boolean {
        val state = _gameState.value
        return state.winState == WinState.NONE &&
            (state.turn != playerSide || _animState.value.pieceToAnimate != null)
    }

    /**
     * Computes a full-strength Stockfish move hint for the player's turn (B5).
     * Requires an attached engine, guards turn state, and cancels previous hint requests.
     */
    fun requestHint() {
        val current = _gameState.value
        if (current.turn == playerSide && current.winState == WinState.NONE) {
            hintUsedOnCurrentTurn = true
        }
        hintJob?.cancel()
        hintJob = scope.launch { computeHintDirectly() }
    }

    suspend fun computeHintDirectly() {
        val current = _gameState.value
        if (current.turn != playerSide || current.winState != WinState.NONE) return
        hintUsedOnCurrentTurn = true
        val engine = chessEngine ?: return

        val allyPositions = if (current.turn == Set.WHITE) current.positionsWhite else current.positionsBlack
        val allyPieces = if (current.turn == Set.WHITE) current.piecesWhite else current.piecesBlack
        val enemyPositions = if (current.turn == Set.WHITE) current.positionsBlack else current.positionsWhite
        val enemyPieces = if (current.turn == Set.WHITE) current.piecesBlack else current.piecesWhite

        withEngineStrength(engine, EngineDifficulty.HARD) {
            val move = pickMoveStockfish(engine, current, enemyPositions, enemyPieces, allyPositions, allyPieces)
            if (move.position != INVALID_POSITION && move.pieceIndex != -1) {
                val from = allyPositions[move.pieceIndex]
                _hintSquares.value = listOf(from, move.position)
            } else {
                _hintSquares.value = emptyList()
            }
        }
    }

    fun clearHint() {
        _hintSquares.value = emptyList()
    }

    private var gameMoves: Job? = null
    private var chessEngine: ChessEngine? = null

    /** Current engine difficulty (issue #39 Phase 4). Applied to the engine on attach + on change. */
    private var engineDifficulty: EngineDifficulty = initialEngineDifficulty

    private val _playerSide = MutableStateFlow(Set.WHITE)

    /**
     * The side the player is playing as, as a flow so the board can flip when it changes. Kept
     * alongside the plain [playerSide] `var` rather than replacing it: `:chess-core` is published,
     * and the RN consumer assigns that property.
     */
    val playerSideFlow: StateFlow<Set> get() = _playerSide

    /**
     * The side the player is playing as. Defaults to WHITE. (issue #39 Phase 4).
     *
     * Assigning this **starts the opponent** when the new side hands them the move — picking Black
     * before White has opened, say. Nothing else does: engine turns are otherwise driven by
     * `animationEnd()`, and after `resetGame()` there is no animation to end, so a fresh game as
     * Black used to sit on White's move forever with every board correctly refusing taps.
     */
    var playerSide: Set
        get() = _playerSide.value
        set(value) {
            if (_playerSide.value == value) return
            _playerSide.value = value
            maybeResumeEngine()
        }

    /** `true` when a real engine (Stockfish) drives the opponent; `false` = built-in CPU fallback.
     *  Used for PGN player naming (issue #39 Phase 3: Black = "Stockfish" vs "CPU"). */
    val engineAttached: Boolean get() = chessEngine != null

    private val _engineAttachedFlow = MutableStateFlow(false)

    /**
     * [engineAttached], observable. Entry points attach Stockfish asynchronously, after the first
     * frame, so a UI that reads the plain getter (the Hint button does) would not show the engine
     * until something unrelated recomposed it.
     */
    val engineAttachedFlow: StateFlow<Boolean> = _engineAttachedFlow.asStateFlow()

    companion object {
        private val logger = Logger.withTag("GameViewModel")

        /**
         * Budget for each analysis search, live or of a saved game, whatever the opponent's difficulty.
         * On a Pixel 7a that is about 230,000 nodes, single-threaded.
         */
        internal const val ANALYSIS_THINK_TIME_MS = 500L
    }

    /**
     * Set once [attachEngine] has run, whatever it was handed. Until then the opponent must not be
     * started, because entry points attach Stockfish asynchronously: a resume that fired first would
     * have `pickMoveStockfish` fall through to the capture-preferring random `pickMoveCPU`, so
     * choosing Black would open every game with a junk move a fraction of a second before the real
     * engine arrived. `attachEngine` re-runs the resume itself, so nothing is lost by waiting.
     *
     * It is deliberately **not** `chessEngine != null`: the desktop and wasm entry points call
     * `attachEngine(null)` when Stockfish fails to start, and that seat is settled too — the CPU
     * fallback is then the opponent and has to be able to open.
     */
    private var engineAttachSettled = false

    fun attachEngine(engine: ChessEngine?) {
        chessEngine?.close()
        chessEngine = engine
        _engineAttachedFlow.value = engine != null
        engineAttachSettled = true
        // Apply the current difficulty to the new engine (issue #39 Phase 4). The default no-op
        // configure() leaves the CPU fallback unaffected; real engines send the setoption.
        applyDifficulty()
        // Resume-later: if the game was restored from autosave and it's the engine's move, nudge the
        // turn-driven engine flow (mirrors `animationEnd()`'s engine branch). Also the point where a
        // game already waiting on the opponent (a fresh game played as Black) finally gets going.
        maybeResumeEngine()
    }

    /** Updates the engine difficulty and applies it to the attached engine (issue #39 Phase 4). */
    fun setEngineDifficulty(difficulty: EngineDifficulty) {
        engineDifficulty = difficulty
        applyDifficulty()
    }

    private fun applyDifficulty() {
        val engine = chessEngine ?: return
        // Under the lock, so changing the setting mid-analysis can't weaken the analysis.
        scope.launch { engineStrengthMutex.withLock { engine.configure(engineDifficulty) } }
    }

    val engineSide: Set get() = if (playerSide == Set.WHITE) Set.BLACK else Set.WHITE

    private fun maybeResumeEngine() {
        if (!engineAttachSettled) return
        if (_gameState.value.turn != engineSide) return
        if (_gameState.value.winState != WinState.NONE) return
        if (_animState.value.pieceToAnimate != null) return  // don't race an in-flight animation
        gameMoves?.cancel()
        gameMoves = scope.launch {
            if (!tryEngineDrawOffer()) moveEngine()
        }
    }

    fun close() {
        gameMoves?.cancel()
        chessEngine?.close()
        chessEngine = null
        _engineAttachedFlow.value = false
        scope.cancel()
    }

    /** Dismisses the game-over popup but leaves the final position on screen, controls locked. */
    fun hideWindow() = _viewState.update { it.copy(buttonLock = true, hideWindow = true) }

    fun setShow3D(enabled: Boolean) {
        _viewState.value = viewState.value.copy(show3D = enabled, board3DUnavailable = false)
    }

    fun markBoard3DUnavailable() {
        _viewState.value = viewState.value.copy(show3D = false, board3DUnavailable = true)
    }

    /** Records the tapped square; [INVALID_POSITION] clears the selection. */
    fun updateSelected(position: Pair<Int, Int>) = _gameState.update { it.copy(selectedSquare = position) }

    fun playerMoveCheck(): Boolean {
        return true
    }

    /** Plays the player's piece at [selectedPieceIndex] to [newPosition], if that is legal now. */
    fun playerMove(
        selectedPieceIndex: Int,
        newPosition: Pair<Int, Int>,
    ) {
        if (
            gameState.value.turn == playerSide &&
            _gameState.value.winState == WinState.NONE &&
            (if (playerSide == Set.WHITE) _gameState.value.piecesWhite else _gameState.value.piecesBlack).isNotEmpty()
        ) {
            if (_gameState.value.pendingPromotion != null) return
            if (_gameState.value.drawOffer != null) return
            if (selectedPieceIndex == -1) {
                throw IllegalStateException("Cannot identify selected Piece!")
            }

            // Ally/enemy are relative to the player, exactly as they are everywhere else in this
            // function. This one call used to be pinned to White, so playing Black tested the move
            // against *White's* legal moves — no Black move is ever in that list, and every single
            // one was refused as "Cannot move into Check!". Both boards looked frozen.
            val playingWhite = playerSide == Set.WHITE
            val legalMoves = getAllLegalMoves(
                enemyPositions = if (playingWhite) gameState.value.positionsBlack else gameState.value.positionsWhite,
                enemyPieces = if (playingWhite) gameState.value.piecesBlack else gameState.value.piecesWhite,
                allyPositions = if (playingWhite) gameState.value.positionsWhite else gameState.value.positionsBlack,
                allyPieces = if (playingWhite) gameState.value.piecesWhite else gameState.value.piecesBlack,
                castlingRights = gameState.value.castlingRights,
                enPassantTarget = gameState.value.enPassantTarget
            )
            if ((newPosition to selectedPieceIndex) !in legalMoves) {
                logger.w { "Cannot move into Check!" }
                return
            }

            clearHint()
            analysisJob?.cancel()
            val movingPiece = if (playerSide == Set.WHITE) gameState.value.piecesWhite[selectedPieceIndex] else gameState.value.piecesBlack[selectedPieceIndex]
            val preMovePosition = if (playerSide == Set.WHITE) gameState.value.positionsWhite[selectedPieceIndex] else gameState.value.positionsBlack[selectedPieceIndex]
            if (isPromotionMove(movingPiece, newPosition)) {
                _gameState.value = _gameState.value.copy(
                    pendingPromotion = PendingPromotion(
                        pieceIndex = selectedPieceIndex,
                        from = preMovePosition,
                        to = newPosition
                    )
                )
                return  // applied later by promotePawn, or discarded by cancelPromotion
            }

            _gameState.value = deriveNewGameState(pieceIndex = selectedPieceIndex, newPosition = newPosition)
            autosave()

            val rookMove = castlingRookMove(movingPiece, preMovePosition, newPosition)

            if (_gameState.value.winState == WinState.NONE) {
                // Coach is triggered asynchronously in runIdleAnalysis after engine replies
            }

            _animState.value = PieceAnimationState(
                pieceToAnimate = movingPiece,
                animatePositionStart = preMovePosition,
                animatePositionEnd = newPosition,
                secondaryPiece = if (rookMove != null) Rook(playerSide) else null,
                secondaryStart = rookMove?.first ?: INVALID_POSITION,
                secondaryEnd = rookMove?.second ?: INVALID_POSITION
            )
        }
    }

    fun promotePawn(promotion: PromotionType) {
        val pending = _gameState.value.pendingPromotion ?: return
        if (_gameState.value.turn != playerSide || _gameState.value.winState != WinState.NONE) return
        val pawn = if (playerSide == Set.WHITE) _gameState.value.piecesWhite[pending.pieceIndex] else _gameState.value.piecesBlack[pending.pieceIndex]
        _gameState.value = deriveNewGameState(pieceIndex = pending.pieceIndex, newPosition = pending.to, promotion = promotion)
        autosave()

        if (_gameState.value.winState == WinState.NONE) {
            // Coach is triggered asynchronously in runIdleAnalysis after engine replies
        }

        _animState.value = PieceAnimationState(
            pieceToAnimate = pawn, animatePositionStart = pending.from, animatePositionEnd = pending.to
        )
    }

    fun cancelPromotion() {
        _gameState.value = _gameState.value.copy(pendingPromotion = null)
    }

    /**
     * Clears the in-flight animation. Returns false when there was none, which is how a second
     * end-of-animation callback for the same move is ignored.
     */
    private fun clearAnimation(): Boolean {
        if (_animState.value.pieceToAnimate == null) return false
        _animState.update { it.copy(pieceToAnimate = null, secondaryPiece = null) }
        return true
    }

    private fun unlockMoveButton() = _viewState.update { it.copy(moveButtonLock = false) }

    fun animationEnd() {
        if (!clearAnimation()) return

        if (_gameState.value.turn == engineSide) {
            gameMoves?.cancel()
            gameMoves = scope.launch {
                if (!tryEngineDrawOffer()) moveEngine()
            }
        } else {
            unlockMoveButton()
            analysisJob?.cancel()
            analysisJob = scope.launch {
                runIdleAnalysis()
            }
        }
    }

    private suspend fun moveEngine() {
        val chooser = opponentChooser
        moveCPU { enemyPositions, enemyPieces, allyPositions, allyPieces ->
            val state = _gameState.value
            chooser?.let { pickMoveFromChooser(it, state, enemyPositions, enemyPieces, allyPositions, allyPieces) }
                ?: engineStrengthMutex.withLock {
                    pickMoveStockfish(
                        chessEngine,
                        state,
                        enemyPositions,
                        enemyPieces,
                        allyPositions,
                        allyPieces
                    )
                }
        }
    }

    @kotlin.concurrent.Volatile
    private var opponentChooser: OpponentMoveChooser? = null

    /**
     * Lets [chooser] pick the engine side's moves from the next engine turn on; `null` restores the
     * engine. The attached engine still serves hints, assessments and draw offers. A move the
     * chooser declines, throws on or gets wrong is played by the engine instead, so the game never
     * stalls.
     */
    fun setOpponentMoveChooser(chooser: OpponentMoveChooser?) {
        opponentChooser = chooser
    }

    /** Who plays the engine side, for PGN tags: the chooser's name, else "Stockfish" or "CPU". */
    val opponentName: String
        get() = opponentChooser?.name ?: if (engineAttached) "Stockfish" else "CPU"

    private var drawOfferJob: Job? = null

    fun requestDrawOffer() {
        if (drawOfferJob?.isActive == true) return // still waiting for the answer to the last one
        drawOfferJob = scope.launch { offerDraw() }
    }

    suspend fun offerDraw() {
        if (!canOfferDraw(_gameState.value, playerSide)) return
        _gameState.value = _gameState.value.copy(
            drawOffer = playerSide,
            lastDrawOfferFullmove = _gameState.value.fullmoveNumber
        )
        val offeredState = _gameState.value
        val eval = engineStrengthMutex.withLock { evaluatePositionCp(chessEngine, offeredState) }
        currentCoroutineContext().ensureActive() // reset meanwhile: the answer is for the old game
        // Flip the eval logic depending on the engine's side
        val shouldEngineAccept = if (engineSide == Set.BLACK) shouldBlackAcceptDraw(eval, offeredState) else shouldWhiteAcceptDraw(eval, offeredState)
        if (shouldEngineAccept) {
            _gameState.value = _gameState.value.copy(
                winState = WinState.DRAW,
                drawOffer = null
            )
            autosave()  // terminal: persist the agreed draw so resume shows it (or clears on reload)
        } else {
            _gameState.value = _gameState.value.copy(
                drawOffer = null,
                drawOfferDeclinedBy = engineSide
            )
            scope.launch {
                delay(3000)
                if (_gameState.value.drawOfferDeclinedBy == engineSide) {
                    _gameState.value = _gameState.value.copy(drawOfferDeclinedBy = null)
                }
            }
        }
    }

    suspend fun tryEngineDrawOffer(): Boolean {
        val state = _gameState.value
        if (state.turn != engineSide) return false
        val preconditions = if (engineSide == Set.BLACK) blackDrawOfferPreconditions(state) else whiteDrawOfferPreconditions(state)
        if (!preconditions) return false
        val eval = engineStrengthMutex.withLock { evaluatePositionCp(chessEngine, state) }
        currentCoroutineContext().ensureActive() // reset meanwhile: `state` is the old game
        val shouldOffer = if (engineSide == Set.BLACK) shouldBlackOfferDraw(eval) else shouldWhiteOfferDraw(eval)
        if (shouldOffer) {
            _gameState.value = state.copy(
                drawOffer = engineSide,
                lastDrawOfferFullmove = state.fullmoveNumber
            )
            return true
        }
        return false
    }

    fun acceptDrawOffer() {
        val state = _gameState.value
        if (state.drawOffer == engineSide && state.winState == WinState.NONE) {
            _gameState.value = state.copy(drawOffer = null, winState = WinState.DRAW)
            autosave()  // terminal draw: persist so resume reflects it
        }
    }

    fun declineDrawOffer() {
        if (_gameState.value.drawOffer == engineSide) {
            _gameState.value = _gameState.value.copy(drawOffer = null)
            gameMoves?.cancel()
            gameMoves = scope.launch { moveEngine() }
        }
    }

    /** Like [animationEnd] but without handing the turn on: only unlocks the player's controls. */
    fun updateUI() {
        if (clearAnimation() && _gameState.value.turn == playerSide) unlockMoveButton()
    }

    fun resetGame(show3D: Boolean = viewState.value.show3D) {
        logger.i { "Game reset" }
        // The opponent may still be thinking about the old game, over its move or a draw offer. Neither
        // may land on this one.
        gameMoves?.cancel()
        drawOfferJob?.cancel()
        hintUsedOnCurrentTurn = false
        clearHint()
        _gameState.value = GameUiState()
        _viewState.value = ViewState(show3D = show3D)
        _animState.value = PieceAnimationState()
        // The fresh empty game replaces the autosaved one; drop the stale snapshot so a relaunch
        // doesn't restore into a board the user already abandoned.
        snapshotSink?.clear()
        // A new game always starts on White, so when the player is Black the opponent moves first.
        // No animation ends here, so this is the only thing that can start them.
        maybeResumeEngine()
    }

    /**
     * Writes the current game to [snapshotSink] (if configured). Called explicitly at move /
     * draw-resolution boundaries — **not** on transient `selectedSquare` updates — so the autosave
     * reflects positions a user would actually want to resume from. Gated on a non-empty board so
     * the very first save of a brand-new game (before any move) is skipped.
     */
    private fun autosave() {
        val sink = snapshotSink ?: return
        val state = _gameState.value
        if (state.positionsWhite.isEmpty() && state.positionsBlack.isEmpty()) return
        runCatching {
            sink.save(GameSnapshotMapper.fromState(state))
        }.onFailure { logger.w(it) { "Autosave failed" } }
    }

    suspend fun moveCPU(
        turn: Set = _gameState.value.turn,
        pickMove: suspend (
            enemyPositions: List<Pair<Int, Int>>, enemyPieces: List<Piece>,
            allyPositions: List<Pair<Int, Int>>, allyPieces: List<Piece>,
        ) -> SelectedMove,
    ) {
        _gameState.update { it.copy(turn = turn, selectedSquare = INVALID_POSITION) }
        logger.d { "MOVEBUTTONLOCK=TRUE" }; _viewState.value = _viewState.value.copy(moveButtonLock = true)

        val current = _gameState.value
        val whiteMoves = turn == Set.WHITE
        val allyPositions = if (whiteMoves) current.positionsWhite else current.positionsBlack
        val allyPieces = if (whiteMoves) current.piecesWhite else current.piecesBlack
        val enemyPositions = if (whiteMoves) current.positionsBlack else current.positionsWhite
        val enemyPieces = if (whiteMoves) current.piecesBlack else current.piecesWhite
        if (allyPieces.isEmpty() || current.winState != WinState.NONE) return

        // Snapshot the pre-move state
        val stateBefore = _gameState.value

        val selectedMove = pickMove(enemyPositions, enemyPieces, allyPositions, allyPieces)
        // An engine may answer a cancelled search with null, which picks a CPU move without suspending.
        currentCoroutineContext().ensureActive()
        val newPosition = selectedMove.position
        val movingPiece = allyPieces[selectedMove.pieceIndex]
        val preMovePosition = allyPositions[selectedMove.pieceIndex]

        // Update previous move's cpAfter if available (harvested from engine search)
        if (selectedMove.evaluationCp != null && _gameState.value.moveHistory.isNotEmpty()) {
            val updatedHistory = _gameState.value.moveHistory.toMutableList()
            val lastIndex = updatedHistory.lastIndex
            updatedHistory[lastIndex] = updatedHistory[lastIndex].copy(cpAfter = selectedMove.evaluationCp)
            _gameState.value = _gameState.value.copy(moveHistory = updatedHistory)
        }

        _gameState.value = deriveNewGameState(
            pieceIndex = selectedMove.pieceIndex,
            newPosition = newPosition,
            promotion = selectedMove.promotion,
        )
        autosave()

        val rookMove = castlingRookMove(movingPiece, preMovePosition, newPosition)

        _animState.value = PieceAnimationState(
            pieceToAnimate = allyPieces[selectedMove.pieceIndex],
            animatePositionStart = allyPositions[selectedMove.pieceIndex],
            animatePositionEnd = selectedMove.position,
            secondaryPiece = if (rookMove != null) Rook(turn) else null,
            secondaryStart = rookMove?.first ?: INVALID_POSITION,
            secondaryEnd = rookMove?.second ?: INVALID_POSITION
        )
    }

    // The pure transition lives in the top-level applyMove (Move.kt), which derives the
    // ally/enemy split from _gameState.value.turn; this adds repetition history, win/draw
    // evaluation and the MoveRecord on top.
    private fun deriveNewGameState(
        pieceIndex: Int,
        newPosition: Pair<Int, Int>,
        promotion: PromotionType? = null
    ): GameUiState {
        val state = _gameState.value
        val movedState = applyMove(state, pieceIndex, newPosition, promotion)
        
        val priorHistory = if (movedState.halfmoveClock == 0) emptyList()
            else state.positionHistory.ifEmpty { listOf(FenConverter.positionKey(state)) }
        val newState = movedState.copy(positionHistory = priorHistory + FenConverter.positionKey(movedState))
        val winStateApplied = applyWinConditions(newState)
        val finalState = if (winStateApplied.winState != WinState.NONE) winStateApplied
                         else applyDrawConditions(winStateApplied)

        // Append a MoveRecord for PGN/history. Built last so SAN's `#`/`+` suffix can use the
        // post-move win/check evaluation. preMove = _gameState.value (the caller has not yet
        // published the new state).
        val preMove = _gameState.value
        val enemyInCheck = if (preMove.turn == Set.WHITE) finalState.inCheckBlack else finalState.inCheckWhite
        val checkSuffix = when {
            finalState.winState == WinState.WHITE || finalState.winState == WinState.BLACK -> "#"
            enemyInCheck -> "+"
            else -> ""
        }
        
        // Every caller moves the side whose turn it is, so the mover's lists follow from preMove.
        val whiteMoved = preMove.turn == Set.WHITE
        val movingPiece = (if (whiteMoved) preMove.piecesWhite else preMove.piecesBlack)[pieceIndex]
        val fromPosition = (if (whiteMoved) preMove.positionsWhite else preMove.positionsBlack)[pieceIndex]
        val captureOccurred = newPosition in (if (whiteMoved) preMove.positionsBlack else preMove.positionsWhite) ||
            (movingPiece is Pawn && fromPosition.second != newPosition.second && newPosition == preMove.enPassantTarget)
        val castleRook = castlingRookMove(movingPiece, fromPosition, newPosition)

        val isPlayerMove = preMove.turn == playerSide
        val hintUsed = isPlayerMove && hintUsedOnCurrentTurn
        if (isPlayerMove) {
            hintUsedOnCurrentTurn = false
        }

        val record = MoveRecord(
            uci = UciMoveConverter.appMoveToUci(fromPosition, newPosition) +
                (promotion?.uciChar?.toString() ?: ""),
            san = SanConverter.toSan(
                preMove = preMove,
                pieceIndex = pieceIndex,
                from = fromPosition,
                to = newPosition,
                movingPiece = movingPiece,
                isCapture = captureOccurred,
                promotion = promotion,
                castleRook = castleRook,
                checkSuffix = checkSuffix,
            ),
            fenAfter = FenConverter.gameStateToFen(finalState),
            hintUsed = hintUsed,
        )
        return finalState.copy(moveHistory = preMove.moveHistory + record)
    }

    private var engineJob: Job? = null
    var aiCoachEnabled: Boolean = true

    var onMoveCoached: ((fenBefore: String, moveRecord: MoveRecord) -> Unit)? = null

    private var analysisJob: Job? = null

    private suspend fun runIdleAnalysis() {
        val engine = chessEngine ?: return
        val state = _gameState.value
        val history = state.moveHistory
        if (history.isEmpty()) return

        // Look for the most recent unassessed player move.
        // If it's the player's turn, the history ends with the engine's move.
        // Player's last move is at lastIndex - 1.
        //
        // Deliberately **not** filtered on `cpAfter != null`. `cpAfter` is a by-product of
        // Stockfish's search for its *reply*, so it exists only when Stockfish chose the reply.
        // Once an OpponentMoveChooser (Maia) plays the engine side, no search runs and `cpAfter`
        // stays null on every player move — the filter then matched nothing, so no move was ever
        // assessed, `onMoveCoached` never fired, and the board lost its move-quality colours with
        // nothing failing. The score is computed below instead when the reply didn't supply it.
        val targetIndex = history.indexOfLast {
            val isPlayerMove = if (playerSide == Set.WHITE) history.indexOf(it) % 2 == 0 else history.indexOf(it) % 2 != 0
            isPlayerMove && it.assessment == null
        }

        if (targetIndex == -1) return

        val playerRecord = history[targetIndex]

        // FEN before player's move
        val fenBefore = if (targetIndex == 0) {
            FenConverter.gameStateToFen(GameUiState()) // Initial state
        } else {
            history[targetIndex - 1].fenAfter
        }

        // At full strength with a fixed budget, never the opponent's setting. Skill Level exists to
        // make Stockfish choose weaker moves, so on Easy the coach's "X was stronger" named a move
        // that wasn't in 9 of 53 cases on the golden set (2 of 72 this way). `cpAfter`, harvested
        // from Stockfish's search for its own reply, ran at the opponent's strength too, so it is
        // only the fallback here.
        //
        // Bounded by movetime, not depth, as requested in RAG-1 B1a.4.
        val (evaluatedCp, bestMoveResult) = withEngineStrength(engine, EngineDifficulty.MAX) {
            // evaluate() is White-perspective, like the harvested score, so the two are
            // interchangeable (GameHistoryBackfiller makes the same substitution).
            val played = engine.evaluate(playerRecord.fenAfter, ANALYSIS_THINK_TIME_MS)
            // One search does both jobs: the score it reports *is* the eval of the best move, and
            // its UCI is what the coach needs to name the alternative. Both are already normalized
            // to White's perspective by every transport, matching what evaluate() returns.
            played to engine.getBestMove(fenBefore, ANALYSIS_THINK_TIME_MS)
        }
        // No material fallback on purpose: cpBest comes from Stockfish, and grading a Stockfish
        // score against a piece count would mislabel the move. A null leaves it unassessed.
        val cpPlayed = evaluatedCp ?: playerRecord.cpAfter ?: return

        // A null result, or a search that reported no score, must not cost the move its assessment
        // — evaluatePositionCp still answers, degrading to material balance with no engine. Losing
        // the assessment loses the coach line for that ply, which is the whole feature.
        val stateBefore = FenConverter.fenToGameState(fenBefore)
        val cpBest = bestMoveResult?.evaluationCp ?: withEngineStrength(engine, EngineDifficulty.MAX) {
            evaluatePositionCp(engine, stateBefore, ANALYSIS_THINK_TIME_MS)
        }

        // Motif detection (fast)
        val stateBeforeObj = FenConverter.fenToGameState(fenBefore)
        val (fromSquare, toSquare) = UciMoveConverter.parseUciMove(playerRecord.uci)
        val movingSide = if (targetIndex % 2 == 0) Set.WHITE else Set.BLACK
        val stateAfterObj = FenConverter.fenToGameState(playerRecord.fenAfter)
        val detected = MotifDetector.detectDetailed(
            stateBefore = stateBeforeObj,
            stateAfter = stateAfterObj,
            movingSide = movingSide,
            toSquare = toSquare,
            fromSquare = fromSquare,
            promoted = playerRecord.uci.length > 4,
            // The previous ply's destination, so a capture on the same square reads as a recapture
            // rather than as winning material.
            previousToSquare = history.getOrNull(targetIndex - 1)
                ?.let { UciMoveConverter.parseUciMove(it.uci).second },
        )

        val baseAssessment = MoveAssessor.assessMove(
            mover = movingSide,
            cpBefore = cpBest, // By definition, eval of board before move is the eval of the best move
            cpPlayed = cpPlayed,
            cpBest = cpBest,
            motifs = detected.motifs,
            motifDetails = detected.details,
            bestMoveUci = bestMoveResult?.uci,
            // Resolved here because `stateBeforeObj` is the position the alternative would be played
            // from, and nothing downstream has it. Null when the engine named no move, or named one
            // this position cannot play — the coach then simply doesn't offer an alternative.
            bestMoveSan = bestMoveResult?.uci
                ?.takeIf { it != playerRecord.uci }
                ?.let { SanConverter.sanForUci(stateBeforeObj, it) },
        )
        
        val assessment = if (bestMoveResult != null && bestMoveResult.uci != playerRecord.uci && bestMoveResult.uci.length >= 4) {
            val uci = bestMoveResult.uci
            val (bestFrom, bestTo) = runCatching { UciMoveConverter.parseUciMove(uci) }.getOrNull() ?: Pair(INVALID_POSITION, INVALID_POSITION)
            if (bestFrom != INVALID_POSITION && bestTo != INVALID_POSITION) {
                val allyPositions = if (movingSide == Set.WHITE) stateBeforeObj.positionsWhite else stateBeforeObj.positionsBlack
                val bPieceIndex = allyPositions.indexOf(bestFrom).takeIf { it >= 0 }
                if (bPieceIndex != null) {
                    val bestPromoted = uci.length > 4
                    val bestPromotion = if (bestPromoted) PromotionType.entries.firstOrNull { it.uciChar == uci[4] } else null
                    val stateAfterBest = runCatching { applyMove(stateBeforeObj, bPieceIndex, bestTo, bestPromotion) }.getOrNull()
                    if (stateAfterBest != null) {
                        val bestDetected = MotifDetector.detectDetailed(
                            stateBefore = stateBeforeObj,
                            stateAfter = stateAfterBest,
                            movingSide = movingSide,
                            toSquare = bestTo,
                            fromSquare = bestFrom,
                            promoted = bestPromoted,
                            previousToSquare = history.getOrNull(targetIndex - 1)?.let {
                                runCatching { UciMoveConverter.parseUciMove(it.uci).second }.getOrNull()
                            }
                        )
                        baseAssessment.copy(
                            bestMoveMotifs = bestDetected.motifs,
                            bestMoveMotifDetails = bestDetected.details
                        )
                    } else baseAssessment
                } else baseAssessment
            } else baseAssessment
        } else {
            baseAssessment
        }

        // Update history safely
        val currentHistory = _gameState.value.moveHistory.toMutableList()
        // Ensure we haven't lost sync
        if (targetIndex < currentHistory.size && currentHistory[targetIndex].uci == playerRecord.uci) {
            // cpAfter is written back too, so the saved record carries the score its assessment
            // was graded against whichever side chose the reply.
            val updatedRecord = playerRecord.copy(cpAfter = cpPlayed, assessment = assessment)
            currentHistory[targetIndex] = updatedRecord
            _gameState.value = _gameState.value.copy(moveHistory = currentHistory)
            autosave()
            
            if (_gameState.value.winState == WinState.NONE) {
                onMoveCoached?.invoke(fenBefore, updatedRecord)
            }
        }
    }
}
