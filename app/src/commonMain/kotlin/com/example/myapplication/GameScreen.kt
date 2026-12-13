package com.example.myapplication

import com.example.myapplication.board3d.Board3D
import com.example.myapplication.board3d.Board3DSupport
import com.example.myapplication.board3d.BoardSquare
import com.example.myapplication.board3d.HighlightTone
import com.example.myapplication.board3d.HighlightedSquare
import com.example.myapplication.board3d.Board3DSessionState
import com.example.myapplication.board3d.OrbitCameraController
import com.example.myapplication.persistence.GameActions
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.SavedGame
import com.example.myapplication.persistence.LocalAppSettings
import com.example.myapplication.share.PgnSharer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import com.example.myapplication.ui.theme.BoardDarkSquare
import com.example.myapplication.ui.theme.BoardLightSquare
import com.example.myapplication.ui.theme.CaptureMarker
import com.example.myapplication.ui.theme.MoveMarker
import com.example.myapplication.ui.theme.SelectionBlockedRing
import com.example.myapplication.ui.theme.SelectionRing
import com.example.myapplication.movecoach.MoveCoachManager
import com.example.myapplication.movecoach.MoveCoachPanel
import com.example.myapplication.movecoach.SquareInsight
import com.example.myapplication.movecoach.MoveCoachUiState
import com.example.myapplication.movecoach.narratedText
import com.example.myapplication.movecoach.highlightTone
import com.example.myapplication.opening.OpeningExplainerPanel
import com.example.myapplication.opening.cloudCoachConfigured
import game.app.generated.resources.Res
import game.app.generated.resources.cancel_button
import game.app.generated.resources.game_end_message_no_winner
import game.app.generated.resources.game_end_message_winner
import game.app.generated.resources.king_dark
import game.app.generated.resources.king_light
import game.app.generated.resources.no_winner
import game.app.generated.resources.play_again_button
import game.app.generated.resources.promotion_prompt
import game.app.generated.resources.reset_button
import game.app.generated.resources.accept_button
import game.app.generated.resources.decline_button
import game.app.generated.resources.draw_offer_prompt
import game.app.generated.resources.board_3d_unavailable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

internal val THREE_D_CONTROL_CONTAINER_COLOR = Color.Transparent
internal val THREE_D_CONTROL_CONTENT_COLOR = Color.Black
internal val THREE_D_CONTROL_ACCENT_COLOR = Color.LightGray.copy(alpha = 0.70f)
internal val THREE_D_CONTROL_DISABLED_CONTENT_COLOR = Color.Black.copy(alpha = 0.38f)
internal val THREE_D_CONTROL_DISABLED_ACCENT_COLOR = Color.LightGray.copy(alpha = 0.38f)

/**
 * Whether the game screen puts its buttons in rails beside the board instead of above and below it.
 *
 * Decided by the window's shape, not the device: a phone (which the Android manifest and the iOS
 * Info.plist hold in landscape), a tablet on its side, and a wide desktop or browser window all get
 * the rails. A window wider than it is tall has its spare room at the sides, so that is where the
 * buttons go, and the board keeps the full height.
 */
internal fun usesSideControls(width: Dp, height: Dp): Boolean = width > height

/**
 * Width of the slot each landscape button rail sits in, sized for the longest label, "Cancel
 * Explain". The buttons take their own label's width and hug the slot's outer edge; a larger font
 * scale wraps a label onto two lines rather than clipping it.
 */
internal val SIDE_RAIL_WIDTH = 136.dp

/** Narrower than Material's 24dp, so a rail button's label sits close to the edge it hugs. */
private val SIDE_RAIL_BUTTON_PADDING = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/**
 * The most of the window's height the coach strip may take under the 3D board in landscape. Longer
 * text scrolls inside it.
 *
 * The default camera would leave the board's near edge at about 77% of the viewport's height, and
 * its frame to the bottom edge, so the strip (plus the bottom inset under it) is passed to the
 * camera as a viewport reserve and the board is lifted clear of it rather than shrunk.
 */
private const val LANDSCAPE_3D_COACH_HEIGHT_FRACTION = 0.2f

/** In the 2D landscape layout the coach shares the right-hand margin with the game buttons. */
private const val LANDSCAPE_2D_COACH_HEIGHT_FRACTION = 0.4f

@Composable
private fun TransparentUnderlineButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    // The 3D defaults read on the rendered scene; the 2D board sits on a themed surface, where
    // light grey on the light theme's paper background would all but vanish.
    accentColor: Color = THREE_D_CONTROL_ACCENT_COLOR,
    disabledAccentColor: Color = THREE_D_CONTROL_DISABLED_ACCENT_COLOR,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val underlineColor = if (enabled) accentColor else disabledAccentColor
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = THREE_D_CONTROL_CONTAINER_COLOR,
            contentColor = accentColor,
            disabledContainerColor = THREE_D_CONTROL_CONTAINER_COLOR,
            disabledContentColor = disabledAccentColor,
        ),
        contentPadding = contentPadding,
        modifier = modifier.drawBehind {
            // The middle third of the button, so it reads as a mark under the (centred) label
            // rather than a rule across the rail. The tap target is still the whole button.
            val strokeWidth = 1.dp.toPx()
            val y = size.height - strokeWidth / 2f
            drawLine(
                color = underlineColor,
                start = Offset(size.width / 3f, y),
                end = Offset(size.width * 2f / 3f, y),
                strokeWidth = strokeWidth,
            )
        },
        content = content,
    )
}

/**
 * Parses an algebraic square ("e4") into board coordinates, or null if it isn't one.
 *
 * Explicit bounds rather than a try/catch: the input comes from model prose via
 * `MoveCoachManager.squaresNamedIn`, so "not a square" is an ordinary outcome to filter out, not
 * an exception to swallow.
 */
internal fun algebraicToSquare(algebraic: String): BoardSquare? {
    if (algebraic.length != 2) return null
    val col = algebraic[0] - 'a'
    val row = '8' - algebraic[1]
    return if (col in 0..7 && row in 0..7) BoardSquare(row, col) else null
}

/** Reads the strategic situation on [pos] and hands it to the coach. Shared by the 2D and 3D boards. */
private fun explainSquareAt(
    pos: Pair<Int, Int>,
    gameState: GameUiState,
    viewer: Set,
    moveCoachManager: com.example.myapplication.movecoach.MoveCoachManager,
) {
    moveCoachManager.explainSquare(
        square = UciMoveConverter.positionToUciSquare(pos),
        headline = SquareInsight.buildHeadline(gameState, pos, viewer),
        explanation = SquareInsight.buildExplanation(gameState, pos, viewer),
    )
}

@Composable
fun GameScreen(
    windowSize: WindowWidthSizeClass,
    viewModel: GameViewModel,
    board3D: Board3DSupport? = null,
    gameHistory: GameHistoryRepository? = null,
    pgnSharer: PgnSharer? = null,
    switchTopPadding: Dp = 8.dp,
    onOpenHistory: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    // Null hides the entry point (the web build has no Chat; Rules shows when an answerer exists).
    onOpenRules: (() -> Unit)? = {},
    onOpenChat: (() -> Unit)? = {},
    onOpenOnline: (() -> Unit)? = null,
    onSaveFinished: ((SavedGame) -> Unit)? = null,
    belowBoard: (@Composable () -> Unit)? = null,
) {
    val gameState by viewModel.gameState.collectAsState()
    val animState by viewModel.animState.collectAsState()
    val viewState by viewModel.viewState.collectAsState()
    val moveCoachManager = LocalMoveCoachManager.current
    val coachState = moveCoachManager?.coachUiState?.collectAsState()?.value ?: MoveCoachUiState.Hidden

    /**
     * B16 Explain mode: while on, the next board tap asks the coach about that square instead of
     * moving a piece.
     *
     * Opt-in and one-shot, both deliberately. Keying it off "the coach panel is visible" instead
     * makes the board unplayable: `MoveCoachManager` only returns to `Hidden` on attach or
     * `hideWindow()`, so from the second move onward the panel is always showing something and
     * every tap would be swallowed. One-shot means even a mis-tap on the toggle costs one tap, not
     * a stuck mode.
     */
    // Save the ply with the flag: rememberSaveable inputs alone are not validated on restoration,
    // and the engine can finish a move while this destination is absent.
    var explainModePly by rememberSaveable { mutableIntStateOf(-1) }
    val explainMode = explainModePly == gameState.moveHistory.size

    /**
     * Squares the coach line currently on screen names, as board coordinates.
     *
     * Parsed from the text the panel is displaying rather than from a field carried on the Ready
     * state: only a model-authored `Ready` ever populated that field, so the tint was dead on the
     * two paths that produce most of the lines a user actually sees — the deterministic fallback
     * and the no-model coach line — and on Explain mode, which usually lands on one of them.
     */
    val coachHighlights = remember(coachState) {
        val tone = coachState.highlightTone
        // Stated squares first: the manager knows the move's from/to exactly. Prose parsing is the
        // fallback, for squares only the model brought up — it cannot be the primary source, or the
        // tint quietly depends on a template still spelling the move out.
        val stated = (coachState as? MoveCoachUiState.Toned)?.squares.orEmpty()
        val named = stated.ifEmpty { MoveCoachManager.squaresNamedIn(coachState.narratedText.orEmpty()) }
        named.mapNotNull(::algebraicToSquare).map { HighlightedSquare(it, tone) }
    }
    val hintSquares by viewModel.hintSquares.collectAsState()
    // Hints stay NEUTRAL: a hint is a suggestion, not a verdict on something the player did, and
    // painting it green would claim an assessment nobody computed.
    val allHighlights = remember(coachHighlights, hintSquares) {
        if (hintSquares.isNotEmpty()) {
            hintSquares.map { HighlightedSquare(BoardSquare(it.first, it.second)) } + coachHighlights
        } else {
            coachHighlights
        }
    }
    val openingExplainerStateHolder = LocalOpeningExplainerStateHolder.current.takeIf { cloudCoachConfigured }
    var openingRetry by remember(gameState.winState, gameState.fullmoveNumber) { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()
    // The 3D toggle now lives in SettingsScreen and writes to AppSettings.board3DEnabled. Observe it
    // here (when a settings instance is provided via LocalAppSettings — production always provides
    // one through AppRoot; tests that render GameScreen without AppRoot see `null` and fall back to
    // the built-in default, 3D on) and re-run the entry/teardown frame choreography when it flips,
    // so the loader/teardown overlays behave exactly as they did when the Switch was inline.
    val appSettings = LocalAppSettings.current
    val board3DEnabledFlow = remember(appSettings) {
        appSettings?.board3DEnabled ?: kotlinx.coroutines.flow.MutableStateFlow(true)
    }
    val board3DEnabled by board3DEnabledFlow.collectAsState()
    val show3D = viewState.show3D && board3D != null
    // Both boards are drawn from the player's end. Collected rather than read off `viewModel`
    // directly: `playerSide` is a plain `var` there, so a Settings change would not recompose and
    // the board would keep the previous orientation until something else invalidated it.
    val playerSide by viewModel.playerSideFlow.collectAsState()
    // Collected for the same reason: the engine attaches after the first frame, and the Hint button
    // reading the plain `engineAttached` getter stayed hidden until something else recomposed.
    val engineAttached by viewModel.engineAttachedFlow.collectAsState()
    val board3DCameraSession = remember(playerSide) {
        Board3DSessionState(
            initialYawDegrees = if (playerSide == Set.BLACK) OrbitCameraController.BLACK_YAW_DEG else 0f,
        )
    }
    var isEntering3D by remember { mutableStateOf(false) }
    var isTearingDown3D by remember { mutableStateOf(false) }
    var showResetConfirmation by rememberSaveable { mutableStateOf(false) }
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(
        gameState.winState, gameState.fullmoveNumber, viewState.hideWindow,
        openingExplainerStateHolder, openingRetry,
    ) {
        if (viewState.hideWindow) openingExplainerStateHolder?.reset()
        else openingExplainerStateHolder?.explain(gameState)
    }

    // Bridge the persisted setting → the VM's runtime show3D flag, preserving the exact frame
    // choreography the old inline Switch used (teardown holds the surface for two frames while the
    // loader paints; enter gives the surface one frame before mounting). Skipped when there's no
    // 3D backend or the value didn't actually change relative to current runtime state.
    LaunchedEffect(board3DEnabled, board3D != null) {
        if (board3D == null) return@LaunchedEffect
        if (board3DEnabled && !viewState.show3D) {
            // Enter 3D.
            isEntering3D = true
            withFrameNanos { }
            viewModel.setShow3D(true)
            // isEntering3D is cleared by Board3D's onRendererReady/onUnavailable callbacks.
        } else if (!board3DEnabled && viewState.show3D) {
            // Tear down 3D. Keep the existing surface mounted while the teardown overlay paints.
            isTearingDown3D = true
            withFrameNanos { }
            withFrameNanos { }
            viewModel.setShow3D(false)
            withFrameNanos { }
            isTearingDown3D = false
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Landscape: buttons in rails at the sides, coach text along the bottom. Portrait keeps the
        // original stack (nav buttons top-right, game buttons and coach text under the board).
        val sideControls = usesSideControls(maxWidth, maxHeight)
        val landscape3DCoachMaxHeight = maxHeight * LANDSCAPE_3D_COACH_HEIGHT_FRACTION
        // What the landscape 3D board must stay clear of, as fractions of its height: the status bar
        // at the top, and the coach strip at its cap plus the inset under it at the bottom (each
        // with the rails' 4dp). Zero in portrait, where the camera keeps its original framing.
        val density = LocalDensity.current
        val safeTop = with(density) { WindowInsets.safeDrawing.getTop(this).toDp() }
        val safeBottom = with(density) { WindowInsets.safeDrawing.getBottom(this).toDp() }
        val board3DReserveTop = if (sideControls) (safeTop + 4.dp) / maxHeight else 0f
        val board3DReserveBottom =
            if (sideControls) (safeBottom + 4.dp + landscape3DCoachMaxHeight) / maxHeight else 0f
        val coachVisible = coachState !is MoveCoachUiState.Hidden
        if (gameState.winState != WinState.NONE && !viewState.hideWindow) {
            // `gameSaved` guards against double-saves of the same finished game (tapping "Save game"
            // twice). Reset whenever a new game-over is shown (winState transitions back to NONE
            // between games, or hideWindow flips). Keyed on the result token so a genuinely new
            // finished game can be saved even if the previous popup wasn't dismissed.
            var gameSaved by rememberSaveable(gameState.winState, gameState.fullmoveNumber) { mutableStateOf(false) }
            // true = start over; false = just close the popup and keep looking at the final position.
            val resetGame: (Boolean) -> Unit = { reset: Boolean ->
                if (!reset) viewModel.hideWindow() else {
                    explainModePly = -1
                    viewModel.resetGame(show3D = board3DEnabled)
                    moveCoachManager?.hideWindow()
                }
            }
            PopupWindow(onDismiss = resetGame) {
                val (winIcon, gameEndMessageFormat) = when (gameState.winState) {
                    WinState.NONE -> error("Invalid Game State")
                    WinState.WHITE -> Res.drawable.king_light to Res.string.game_end_message_winner
                    WinState.BLACK -> Res.drawable.king_dark to Res.string.game_end_message_winner
                    WinState.DRAW, WinState.STALEMATE -> Res.drawable.no_winner to Res.string.game_end_message_no_winner
                }
                // Decorative: the result line below says the same thing in words.
                Icon(painterResource(winIcon), contentDescription = null, Modifier.size(50.dp), tint = Color.Unspecified)
                Text(
                    text = stringResource(gameEndMessageFormat, gameState.winState),
                    modifier = Modifier.testTag("winnerText"),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleLarge
                )

                Row(horizontalArrangement = Arrangement.SpaceBetween) {
                    for ((label, startOver) in listOf(Res.string.play_again_button to true, Res.string.cancel_button to false)) {
                        Button(onClick = { resetGame(startOver) }, modifier = Modifier.padding(5.dp)) {
                            Text(stringResource(label))
                        }
                    }
                }

                // Save / Share PGN (issue #39 Phase 3). Save writes to GameHistory; Share routes
                // through the platform PgnSharer. Both hidden when there's no gameHistory (Save) /
                // no pgnSharer (Share) — mirroring the board3D-null gating.
                if (gameHistory != null || onSaveFinished != null || pgnSharer != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (gameHistory != null || onSaveFinished != null) {
                            var saveFailed by remember { mutableStateOf(false) }
                            Button(
                                modifier = Modifier
                                    .padding(5.dp)
                                    .testTag("save_game_button"),
                                enabled = !gameSaved,
                                onClick = {
                                    val saved = GameActions.toSavedGame(gameState, viewModel.engineAttached, playerSide = viewModel.playerSide, opponent = viewModel.opponentName)
                                    gameSaved = runCatching {
                                        if (onSaveFinished != null) onSaveFinished(saved)
                                        else gameHistory?.add(saved)
                                    }.isSuccess
                                    saveFailed = !gameSaved
                                }
                            ) {
                                Text(if (gameSaved) "Saved" else if (saveFailed) "Retry save" else "Save game")
                            }
                        }
                        if (pgnSharer != null) {
                            Button(
                                modifier = Modifier
                                    .padding(5.dp)
                                    .testTag("share_pgn_button"),
                                onClick = {
                                    val pgn = GameActions.toPgn(gameState, viewModel.engineAttached, playerSide = viewModel.playerSide, opponent = viewModel.opponentName)
                                    pgnSharer.share(pgn, "game-${PgnSerializer.resultToken(gameState.winState)}.pgn")
                                }
                            ) {
                                Text("Share PGN")
                            }
                        }
                    }
                }
                if (openingExplainerStateHolder != null) {
                    val openingExplainerState by openingExplainerStateHolder.state.collectAsState()
                    Spacer(modifier = Modifier.height(8.dp))
                    OpeningExplainerPanel(
                        state = openingExplainerState,
                        onRetry = { openingRetry++ },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                }
            }
        }

        if (gameState.pendingPromotion != null) {
            PromotionDialog(
                set = gameState.turn,  // always WHITE when pending
                onSelect = viewModel::promotePawn,
                onDismiss = viewModel::cancelPromotion
            )
        }

        // The *opponent's* offer, which is White's when the player is Black — the VM already writes
        // `engineSide` here. Hard-coding BLACK didn't merely hide the dialog for a Black player: an
        // unanswered offer makes `playerMove` return early, so the board froze for the rest of the
        // game with no way to accept or decline.
        if (gameState.drawOffer == viewModel.engineSide && gameState.winState == WinState.NONE) {
            DrawOfferDialog(onAccept = viewModel::acceptDrawOffer, onDecline = viewModel::declineDrawOffer)
        }

        if (show3D) {
            LaunchedEffect(animState.pieceToAnimate) {
                if (animState.pieceToAnimate != null) {
                    kotlinx.coroutines.delay(50)
                    viewModel.animationEnd()
                }
            }
            val fen = remember(gameState) { FenConverter.gameStateToFen(gameState) }
            // Let the loading overlay paint and start animating before the 3D surface composes.
            // The platform surface (notably Android SceneView/Filament) builds its scene
            // synchronously on the UI thread during composition; composing it in the same frame as
            // the loader leaves the spinner no frame to draw. Hold it back two frames.
            var surfaceComposeReady by remember { mutableStateOf(false) }
            var rendererReady by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                withFrameNanos { }
                surfaceComposeReady = true
            }
            Box(modifier = Modifier.fillMaxSize()) {
                if (surfaceComposeReady) {
                Board3D(
                    support = board3D,
                    fen = fen,
                    modifier = Modifier.fillMaxSize(),
                    onUnavailable = {
                        isEntering3D = false
                        rendererReady = true
                        viewModel.markBoard3DUnavailable()
                    },
                    cameraSession = board3DCameraSession,
                    onRendererReady = {
                        isEntering3D = false
                        rendererReady = true
                    },
                    selectedSquare = gameState.selectedSquare
                        .takeIf { it != INVALID_POSITION }
                        ?.let { BoardSquare(it.first, it.second) },
                    highlightedSquares = allHighlights,
                    reserveTop = board3DReserveTop,
                    reserveBottom = board3DReserveBottom,
                    onSquareTapped = onSquareTapped@{ sq ->
                    // Explain mode is opt-in and one-shot (see explainMode). Outside it, a tap is a
                    // move — the board must never stop accepting moves because a panel is open.
                    if (explainMode && moveCoachManager != null) {
                        explainSquareAt(Pair(sq.row, sq.col), gameState, viewModel.playerSide, moveCoachManager)
                        explainModePly = -1
                        return@onSquareTapped
                    }

                    // Route a 3D tap through the same selection/move logic the 2D board uses.
                    // Everything below is relative to the *player's* side, not White: `playerSide`
                    // is a Settings choice, and hard-coding White left the whole 3D board inert for
                    // a player who picked Black (the turn guard never opened).
                    if (animState.pieceToAnimate != null || gameState.turn != playerSide) return@onSquareTapped
                    val playingWhite = playerSide == Set.WHITE
                    val ownPositions = if (playingWhite) gameState.positionsWhite else gameState.positionsBlack
                    val ownPieces = if (playingWhite) gameState.piecesWhite else gameState.piecesBlack
                    val enemyPositions = if (playingWhite) gameState.positionsBlack else gameState.positionsWhite
                    val enemyPieces = if (playingWhite) gameState.piecesBlack else gameState.piecesWhite
                    val pos = Pair(sq.row, sq.col)
                    val selectedPieceIndex = ownPositions.indexOf(gameState.selectedSquare)
                    val legalMoves = if (selectedPieceIndex != -1) {
                        getLegalMovesForPiece(
                            selectedPieceIndex, enemyPositions, enemyPieces, ownPositions, ownPieces,
                            gameState.castlingRights, gameState.enPassantTarget,
                        )
                    } else emptyList()
                    when {
                        pos in legalMoves -> viewModel.playerMove(selectedPieceIndex, pos)
                        pos in ownPositions -> viewModel.updateSelected(pos)
                    }
                    }
                )
                }

                if (isEntering3D || !surfaceComposeReady || !rendererReady) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                            .zIndex(2f)
                            .testTag("board_3d_entering"),
                        contentAlignment = Alignment.Center
                    ) {
                        ChessLoader("Loading 3D Engine")
                    }
                }

                if (isTearingDown3D) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(2f)
                            .testTag("board_3d_tearing_down"),
                        contentAlignment = Alignment.Center
                    ) {
                        ChessLoader("Tearing down 3D board")
                    }
                }
            }

            if (sideControls) {
                // The 3D board keeps the whole window; the controls overlay its side margins, which
                // the default camera leaves empty in landscape, and the coach text runs along the
                // bottom between the rails. Empty parts of the overlay have no pointer input, so
                // taps there still reach the board.
                SideRails(
                    start = {
                        NavigationButtons(
                            onOpenChat = onOpenChat,
                            onOpenRules = onOpenRules,
                            onOpenSettings = onOpenSettings,
                            onOpenHistory = onOpenHistory,
                            onOpenOnline = onOpenOnline,
                            vertical = true,
                        )
                    },
                    end = {
                        GameControls(
                            gameState = gameState,
                            animState = animState,
                            viewState = viewState,
                            viewModel = viewModel,
                            engineAttached = engineAttached,
                            onResetGame = { showResetConfirmation = true },
                            transparentButtons = true,
                            explainMode = explainMode,
                            onToggleExplainMode = moveCoachManager?.let { { explainModePly = if (explainMode) -1 else gameState.moveHistory.size } },
                            vertical = true,
                        )
                    },
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    ) {
                        if (coachVisible) {
                            MoveCoachPanel(
                                state = coachState,
                                modifier = Modifier.heightIn(max = landscape3DCoachMaxHeight),
                                onRetry = moveCoachManager?.let { { it.retry() } },
                            )
                        }
                        belowBoard?.invoke()
                    }
                }
            } else {
                // Stack controls + coach panel at the bottom. Panel fills remaining
                // vertical space below the buttons down to the bottom of the screen;
                // internally scrolls with a 5s auto-scroll delay if text overflows.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 4.dp)
                ) {
                    GameControls(
                        gameState = gameState,
                        animState = animState,
                        viewState = viewState,
                        viewModel = viewModel,
                        engineAttached = engineAttached,
                        onResetGame = { showResetConfirmation = true },
                        transparentButtons = true,
                        explainMode = explainMode,
                        onToggleExplainMode = moveCoachManager?.let { { explainModePly = if (explainMode) -1 else gameState.moveHistory.size } },
                    )
                    if (coachVisible) {
                        MoveCoachPanel(
                            state = coachState,
                            modifier = Modifier.weight(1f, fill = false),
                            onRetry = moveCoachManager?.let { { it.retry() } },
                        )
                    }
                    belowBoard?.invoke()
                }
            }
        } else if (sideControls) {
            // 2D landscape. Unlike the 3D board, this one is a square laid out by Compose, so a coach
            // strip under it would come straight out of the board's size. It takes the full height
            // instead, and the coach text shares the right-hand margin with the game buttons.
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(sideRailInsets())
                    .padding(horizontal = SIDE_RAIL_EDGE_MARGIN, vertical = 4.dp)
            ) {
                val boardSize = maxOf(0.dp, minOf(maxHeight, maxWidth - SIDE_RAIL_WIDTH * 2))
                // Read here, not inside the Row/Column below: layout scopes are DSL-marked, so the
                // outer scope's maxHeight is not implicitly reachable from in there.
                val coachMaxHeight = maxHeight * LANDSCAPE_2D_COACH_HEIGHT_FRACTION
                val accent = MaterialTheme.colorScheme.primary
                val disabledAccent = accent.copy(alpha = 0.38f)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.Start,
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("side_rail_start"),
                    ) {
                        NavigationButtons(
                            onOpenChat = onOpenChat,
                            onOpenRules = onOpenRules,
                            onOpenSettings = onOpenSettings,
                            onOpenHistory = onOpenHistory,
                            onOpenOnline = onOpenOnline,
                            vertical = true,
                            accentColor = accent,
                        )
                    }
                    Board(
                        gameState = gameState,
                        animState = animState,
                        windowSize = windowSize,
                        playerSide = playerSide,
                        updateSelected = viewModel::updateSelected,
                        playerMove = viewModel::playerMove,
                        animationEnd = viewModel::animationEnd,
                        boardMaxSize = boardSize,
                        highlightedSquares = allHighlights,
                        onSquareTapped = if (explainMode && moveCoachManager != null) {
                            { pos ->
                                explainSquareAt(pos, gameState, viewModel.playerSide, moveCoachManager)
                                explainModePly = -1
                            }
                        } else null,
                    )
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("side_rail_end"),
                    ) {
                        // The buttons start at the top; the coach text sits at the bottom.
                        Box(
                            contentAlignment = Alignment.TopEnd,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        ) {
                            GameControls(
                                gameState = gameState,
                                animState = animState,
                                viewState = viewState,
                                viewModel = viewModel,
                                engineAttached = engineAttached,
                                onResetGame = { showResetConfirmation = true },
                                transparentButtons = true,
                                explainMode = explainMode,
                                onToggleExplainMode = moveCoachManager?.let { { explainModePly = if (explainMode) -1 else gameState.moveHistory.size } },
                                vertical = true,
                                accentColor = accent,
                                disabledAccentColor = disabledAccent,
                            )
                        }
                        if (coachVisible) {
                            MoveCoachPanel(
                                state = coachState,
                                // The frame leaves the cutout side unpadded for the buttons'
                                // sake; the text clears a cutout on its edge outright.
                                modifier = Modifier
                                    .heightIn(max = coachMaxHeight)
                                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End)),
                                onRetry = moveCoachManager?.let { { it.retry() } },
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        belowBoard?.invoke()
                    }
                }
            }
        } else {
            // Measure the viewport OUTSIDE the verticalScroll — the scroll gives children infinite
            // max height, so BoxWithConstraints inside it can't cap the board. Capping the board at
            // min(width, 0.85 × height) keeps it fully visible on squat portrait windows while still
            // using the full width on a phone. Landscape windows take the side-rail branch above.
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // Shrink the board cap when the coach panel is visible so it has guaranteed
                // room above the fold (otherwise the panel — which can't use `weight` inside a
                // scrollable Column — sits below the board + controls and needs scrolling).
                val boardHeightFraction = if (coachVisible) 0.65f else 0.85f
                val boardMaxSize = minOf(maxWidth, maxHeight * boardHeightFraction)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                ) {
                    Board(
                        gameState = gameState,
                        animState = animState,
                        windowSize = windowSize,
                        playerSide = playerSide,
                        updateSelected = viewModel::updateSelected,
                        playerMove = viewModel::playerMove,
                        animationEnd = viewModel::animationEnd,
                        boardMaxSize = boardMaxSize,
                        highlightedSquares = allHighlights,
                        onSquareTapped = if (explainMode && moveCoachManager != null) {
                            { pos ->
                                explainSquareAt(pos, gameState, viewModel.playerSide, moveCoachManager)
                                explainModePly = -1
                            }
                        } else null,
                    )

                    Spacer(modifier = Modifier.padding(8.dp))

                    GameControls(
                        gameState = gameState,
                        animState = animState,
                        viewState = viewState,
                        viewModel = viewModel,
                        engineAttached = engineAttached,
                        onResetGame = { showResetConfirmation = true },
                        explainMode = explainMode,
                        onToggleExplainMode = moveCoachManager?.let { { explainModePly = if (explainMode) -1 else gameState.moveHistory.size } },
                    )

                    // Move Coach panel. Unlike the 3D branch (which overlays a non-scrollable
                    // Column where `weight` works), this Column is verticalScroll, so `weight`
                    // is a no-op here — the panel renders at wrap-content with padding, and the
                    // reduced board cap above guarantees it's visible without scrolling.
                    if (coachVisible) {
                        MoveCoachPanel(
                            state = coachState,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            onRetry = moveCoachManager?.let { { it.retry() } },
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    belowBoard?.invoke()
                }
            }
        }

        if (showResetConfirmation) {
            PopupWindow(
                onDismiss = { showResetConfirmation = false }
            ) {
                Text(
                    modifier = Modifier.padding(bottom = 16.dp),
                    text = "Are you sure you want to reset the game?",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium
                )
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Button(
                        modifier = Modifier.padding(5.dp),
                        onClick = {
                            showResetConfirmation = false
                            explainModePly = -1
                            viewModel.resetGame(show3D = board3DEnabled)
                            moveCoachManager?.hideWindow()
                        }
                    ) {
                        Text("Yes")
                    }
                    Button(
                        modifier = Modifier.padding(5.dp),
                        onClick = { showResetConfirmation = false }
                    ) {
                        Text("No")
                    }
                }
            }
        }

        // Portrait only: in landscape the same buttons are the left-hand rail.
        if (!sideControls) {
            NavigationButtons(
                onOpenChat = onOpenChat,
                onOpenRules = onOpenRules,
                onOpenSettings = onOpenSettings,
                onOpenHistory = onOpenHistory,
                onOpenOnline = onOpenOnline,
                vertical = false,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .zIndex(1f)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .offset(y = switchTopPadding)
                    .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
            )
        }
    }
}

/**
 * The Chat / Rules / Settings / History entry points (issue #39; the 3D toggle lives in Settings),
 * and Play Online where the build has it. A null action hides its button — the web build has no Chat.
 *
 * [vertical] is the landscape rail: the same underlined, transparent buttons as Reset/Hint/Explain,
 * stacked from the top against the left edge (see [RailColumn]). Portrait keeps the plain text row.
 */
@Composable
private fun NavigationButtons(
    onOpenChat: (() -> Unit)?,
    onOpenRules: (() -> Unit)?,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenOnline: (() -> Unit)?,
    vertical: Boolean,
    accentColor: Color = THREE_D_CONTROL_ACCENT_COLOR,
    modifier: Modifier = Modifier,
) {
    val entries = listOfNotNull(
        onOpenChat?.let { NavEntry("Chat", "open_chat_button", it) },
        onOpenRules?.let { NavEntry("Rules", "open_rules_button", it) },
        NavEntry("Settings", "open_settings_button", onOpenSettings),
        NavEntry("History", "open_history_button", onOpenHistory),
        onOpenOnline?.let { NavEntry("Play Online", "open_online_button", it) },
    )
    if (vertical) {
        RailColumn(alignEnd = false, modifier = modifier) {
            entries.forEach { entry ->
                TransparentUnderlineButton(
                    onClick = entry.onClick,
                    modifier = Modifier.testTag(entry.testTag),
                    accentColor = accentColor,
                    contentPadding = SIDE_RAIL_BUTTON_PADDING,
                ) {
                    Text(entry.label, textAlign = TextAlign.Center)
                }
            }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
            entries.forEachIndexed { index, entry ->
                if (index > 0) Spacer(modifier = Modifier.width(4.dp))
                TextButton(
                    onClick = entry.onClick,
                    modifier = Modifier.testTag(entry.testTag)
                ) {
                    Text(
                        text = entry.label,
                        color = accentColor,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

private class NavEntry(val label: String, val testTag: String, val onClick: () -> Unit)

/**
 * The landscape frame over the 3D board: [start] and [end] rails against the window's side edges,
 * starting just under the status bar, and [center] filling the strip between them. The sides are
 * padded by [sideRailInsets], not the full safe area: the rails clear a display cutout per button.
 */
@Composable
private fun SideRails(
    start: @Composable ColumnScope.() -> Unit,
    end: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    center: @Composable BoxScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(sideRailInsets())
            .padding(horizontal = SIDE_RAIL_EDGE_MARGIN, vertical = 4.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.Start,
            modifier = Modifier.width(SIDE_RAIL_WIDTH).fillMaxHeight().testTag("side_rail_start"),
            content = start,
        )
        Box(modifier = Modifier.weight(1f).fillMaxHeight(), content = center)
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.width(SIDE_RAIL_WIDTH).fillMaxHeight().testTag("side_rail_end"),
            content = end,
        )
    }
}

@Composable
private fun GameControls(
    gameState: GameUiState,
    animState: PieceAnimationState,
    viewState: ViewState,
    viewModel: GameViewModel,
    engineAttached: Boolean,
    onResetGame: () -> Unit,
    transparentButtons: Boolean = false,
    explainMode: Boolean = false,
    onToggleExplainMode: (() -> Unit)? = null,
    /** Stack the buttons as the right-hand landscape rail (see [RailColumn]). */
    vertical: Boolean = false,
    accentColor: Color = THREE_D_CONTROL_ACCENT_COLOR,
    disabledAccentColor: Color = THREE_D_CONTROL_DISABLED_ACCENT_COLOR,
    modifier: Modifier = Modifier
) {
    val hintEnabled = gameState.turn == viewModel.playerSide &&
        gameState.winState == WinState.NONE &&
        animState.pieceToAnimate == null
    // Each button is declared once; the same set is laid out as a row under the board or as a rail.
    val controlButton: @Composable (label: String, tag: String, enabled: Boolean, onClick: () -> Unit) -> Unit =
        { label, tag, enabled, onClick ->
            val buttonModifier = Modifier.testTag(tag)
            if (transparentButtons) {
                TransparentUnderlineButton(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = buttonModifier,
                    accentColor = accentColor,
                    disabledAccentColor = disabledAccentColor,
                    contentPadding = if (vertical) SIDE_RAIL_BUTTON_PADDING else ButtonDefaults.ContentPadding,
                ) { Text(label, textAlign = TextAlign.Center) }
            } else {
                Button(onClick = onClick, enabled = enabled, modifier = buttonModifier) { Text(label) }
            }
        }
    val buttons: @Composable () -> Unit = {
        controlButton(stringResource(Res.string.reset_button), "reset_button", true, onResetGame)
        if (engineAttached) {
            controlButton("Hint", "hint_button", hintEnabled) { viewModel.requestHint() }
        }
        if (onToggleExplainMode != null) {
            controlButton(
                if (explainMode) "Cancel Explain" else "Explain",
                "move_coach_explain_toggle",
                true,
                onToggleExplainMode,
            )
        }
    }

    Column(
        horizontalAlignment = if (vertical) Alignment.End else Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        if (viewState.board3DUnavailable) {
            Text(
                text = stringResource(Res.string.board_3d_unavailable),
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("board_3d_unavailable")
            )
        }

        if (vertical) {
            RailColumn(alignEnd = true) { buttons() }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
        }
    }
}

enum class SquareType {
    Empty,
    WhitePiece,
    BlackPiece,
    CanMove,
    CannotMove,
    PossibleMove,
    PossibleCapture
}

/**
 * Which board square the grid cell at view position [row]/[column] shows.
 *
 * White sees the board as stored (view row 0 = rank 8, view column 0 = file a); Black sees it
 * rotated 180°, so view (0,0) is h1. The mapping is its own inverse — [boardToView] is the same
 * transform — which is why one function covers both directions.
 *
 * Test tags keep using the **board** square, so UI tests address squares by chess coordinate and are
 * unaffected by the flip.
 */
internal fun viewToBoard(row: Int, column: Int, playingWhite: Boolean): Pair<Int, Int> =
    if (playingWhite) Pair(row, column) else Pair(7 - row, 7 - column)

/** Where board square [square] is drawn. Inverse of [viewToBoard]; `INVALID_POSITION` passes through. */
internal fun boardToView(square: Pair<Int, Int>, playingWhite: Boolean): Pair<Int, Int> =
    if (playingWhite || square == INVALID_POSITION) square else Pair(7 - square.first, 7 - square.second)

private const val BOARD_SQUARE_TEST_TAG_PREFIX = "board_square"

private fun squareTestTag(position: Pair<Int, Int>, squareType: SquareType): String {
    return "${BOARD_SQUARE_TEST_TAG_PREFIX}_${squareType.name}_${position.first}_${position.second}"
}

@Composable
fun RowScope.Square(
    modifier: Modifier,
    isDarkSquare: Boolean,
    squareType: SquareType = SquareType.Empty,
    clickable: Boolean = false,
    testTag: String,
    /** B16/B19: the tone this square is named in, or `null` when the coach isn't naming it. */
    coachHighlight: HighlightTone? = null,
    onClick: (SquareType) -> Unit = {},
    content: @Composable () -> Unit
) {
    val (borderWidth, borderColor, shapeType) = when (squareType) {
        SquareType.CanMove -> Triple(1.dp, SelectionRing, RectangleShape)
        SquareType.CannotMove -> Triple(1.dp, SelectionBlockedRing, RectangleShape)
        SquareType.PossibleMove -> Triple(5.dp, MoveMarker, CircleShape)
        SquareType.PossibleCapture -> Triple(5.dp, CaptureMarker, CircleShape)
        else -> Triple(0.dp, Color.Transparent, RectangleShape)
    }

    Box(
        modifier = modifier
            .weight(1f)
            .aspectRatio(1f)
            .background(
                color = if (isDarkSquare) BoardDarkSquare else BoardLightSquare
            )
            // Tinted rather than bordered: the border slot already encodes selection and legal
            // moves, and a second border there would be read as a move hint.
            .then(
                if (coachHighlight != null) Modifier.background(coachHighlightColor(coachHighlight))
                else Modifier
            )
            .border(borderWidth, borderColor, shapeType)
            .clickable(enabled = clickable, onClick = { onClick(squareType) })
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Wash for a square the coach mentioned, tinted by its verdict. Translucent so the piece and square
 * colour show through.
 *
 * These mirror `ChessSetConventions.HIGHLIGHT_COLORS`, which the 3D backends use, but are authored
 * in sRGB rather than linear because Compose takes sRGB — converting at runtime would make the two
 * boards agree numerically and disagree visually. They are matched by eye, not by formula.
 */
private fun coachHighlightColor(tone: HighlightTone): Color = when (tone) {
    HighlightTone.NEUTRAL -> Color(0x553F51B5)
    HighlightTone.GOOD -> Color(0x552E7D32)
    HighlightTone.INACCURATE -> Color(0x55B26A00)
    HighlightTone.BAD -> Color(0x55C62828)
}

@Composable
fun Board(
    gameState: GameUiState,
    animState: PieceAnimationState,
    windowSize: WindowWidthSizeClass,
    /** The side the player is on. Drives both the flip and which pieces are selectable. */
    playerSide: Set = Set.WHITE,
    updateSelected: (Pair<Int, Int>) -> Unit,
    playerMove: (Int, Pair<Int, Int>) -> Unit,
    animationEnd: () -> Unit,
    /** Caps the board's size so it fits within the viewport. In portrait this is about the full
     *  width; in landscape it is the full height between the side rails. */
    boardMaxSize: Dp = Dp.Unspecified,
    /** Squares named in the current coach line (B16). Rendered on the 2D board as a tint. */
    highlightedSquares: List<HighlightedSquare> = emptyList(),
    onSquareTapped: ((Pair<Int, Int>) -> Unit)? = null,
) {
    // A set, not the list: this is tested once per square, 64 times per recomposition.
    // Last tone wins on a collision, which only happens when a hint and a coach line name the same
    // square; the coach's verdict is the more specific statement, and it is appended second.
    val highlightedPositions = remember(highlightedSquares) {
        highlightedSquares.associate { (it.square.row to it.square.col) to it.tone }
    }

    val playingWhite = playerSide == Set.WHITE
    val ownPositions = if (playingWhite) gameState.positionsWhite else gameState.positionsBlack
    val ownPieces = if (playingWhite) gameState.piecesWhite else gameState.piecesBlack
    val enemyPositions = if (playingWhite) gameState.positionsBlack else gameState.positionsWhite
    val enemyPieces = if (playingWhite) gameState.piecesBlack else gameState.piecesWhite

    // Legal destinations of the selected piece; empty when nothing (or a stuck piece) is selected.
    // Derived from the state rather than written into a MutableState during composition: the
    // write only ever happened while a piece was selected, so a selection cleared anywhere but the
    // board's own click handler (Reset, for one) left the old piece's move dots on the board.
    // BoardSelectionUiTest pins it.
    val targets = remember(gameState, playingWhite) {
        val pieceIndex = if (gameState.selectedSquare == INVALID_POSITION) -1 else ownPositions.indexOf(gameState.selectedSquare)
        if (pieceIndex == -1) emptyList() else getLegalMovesForPiece(
            pieceIndex, enemyPositions, enemyPieces, ownPositions, ownPieces,
            gameState.castlingRights, gameState.enPassantTarget,
        )
    }

    val boxModifier = Modifier
        .then(if (boardMaxSize != Dp.Unspecified) Modifier.size(boardMaxSize) else Modifier.fillMaxWidth())
        // Wider windows get a margin around the board; a phone in portrait uses every pixel.
        .padding(
            when (windowSize) {
                WindowWidthSizeClass.Compact -> 0.dp
                WindowWidthSizeClass.Medium -> 12.dp
                WindowWidthSizeClass.Expanded -> 18.dp
            }
        )

    Layout(
        modifier = boxModifier,
        content = {
            Column(
                modifier = Modifier
                    .testTag("chess_board")
            ) {
                for (row in 0 until BOARD_SIZE) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        for (column in 0 until BOARD_SIZE) {
                            // The grid index is a *view* position; `currentSquare` is the board square
                            // it shows. Playing Black rotates the board 180°, which is what "flip the
                            // board" means — and because the rotation preserves (row + col) parity, the
                            // light/dark pattern comes out right without a second case.
                            val currentSquare = viewToBoard(row, column, playingWhite)

                            val squareType = if (currentSquare == gameState.selectedSquare) {
                                // The selected square says whether the piece on it can go anywhere.
                                if (targets.isEmpty()) SquareType.CannotMove else SquareType.CanMove
                            } else {
                                when {
                                    currentSquare in targets ->
                                        if (currentSquare in enemyPositions) SquareType.PossibleCapture else SquareType.PossibleMove
                                    // These two stay literally white/black: they pick which drawable is
                                    // rendered and they name the test tag. Whether a square is *yours*
                                    // is `currentSquare in ownPositions`, asked separately below.
                                    currentSquare in gameState.positionsWhite -> SquareType.WhitePiece
                                    currentSquare in gameState.positionsBlack -> SquareType.BlackPiece
                                    else -> SquareType.Empty
                                }
                            }

                            val isOwnPiece = currentSquare in ownPositions
                            val clickable = onSquareTapped != null || squareType == SquareType.PossibleMove ||
                                squareType == SquareType.PossibleCapture ||
                                isOwnPiece

                            Square(
                                modifier = Modifier,
                                isDarkSquare = (currentSquare.first + currentSquare.second) % 2 == 1,
                                squareType = squareType,
                                clickable = clickable,
                                testTag = squareTestTag(currentSquare, squareType),
                                coachHighlight = highlightedPositions[currentSquare],
                                onClick = { currentSquareType ->
                                    // `onSquareTapped` is non-null only while Explain mode is armed, and
                                    // it is what made every square clickable above — so in that mode any
                                    // square is a valid target, including empty ones the move logic
                                    // would reject. `else` rather than an early return: two lambdas are
                                    // passed to Square(), so `return@Square` is ambiguous to read even
                                    // where it resolves.
                                    if (onSquareTapped != null) {
                                        onSquareTapped(currentSquare)
                                    } else when (currentSquareType) {
                                        SquareType.PossibleMove, SquareType.PossibleCapture -> {
                                            // Resolve the mover before the selection is cleared.
                                            val idx = ownPositions.indexOf(gameState.selectedSquare)
                                            updateSelected(INVALID_POSITION)
                                            if (idx != -1) {
                                                playerMove(idx, currentSquare)
                                            }
                                        }
                                        // Both colours reach here now — `clickable` only lets a square
                                        // through when it holds one of *your* pieces, so the branch is
                                        // on the turn, not on the colour.
                                        SquareType.WhitePiece, SquareType.BlackPiece ->
                                            if (gameState.turn == playerSide) {
                                                updateSelected(currentSquare)
                                            }
                                        // The selected square holds your piece, so `isOwnPiece` makes it
                                        // clickable too, and tapping it again deselects. Since #153 widened
                                        // `clickable` to own pieces, this case fell into an
                                        // `else -> error("Should not be clickable")` and crashed the app.
                                        // BoardSelectionUiTest pins it.
                                        SquareType.CanMove, SquareType.CannotMove ->
                                            updateSelected(INVALID_POSITION)
                                        // Not clickable outside Explain mode; listed so this `when` stays
                                        // exhaustive and a new SquareType is a compile error, not a crash.
                                        SquareType.Empty -> Unit
                                    }
                                }
                            ) {
                                if (!(animState.pieceToAnimate != null &&
                                        (animState.animatePositionStart == currentSquare ||
                                            animState.animatePositionEnd == currentSquare)) &&
                                    !(animState.secondaryPiece != null &&
                                        (animState.secondaryStart == currentSquare ||
                                            animState.secondaryEnd == currentSquare))) {
                                    // Look the square up in both lists rather than deriving the colour
                                    // from `squareType`: a square can hold only one piece, and the old
                                    // form drew the white list for CanMove/CannotMove, which is the
                                    // *selected* square — so a Black player's selected piece vanished.
                                    val whiteIdx = gameState.positionsWhite.indexOf(currentSquare)
                                    if (whiteIdx != -1) {
                                        Piece(pieceModel = gameState.piecesWhite[whiteIdx])
                                    }
                                    val blackIdx = gameState.positionsBlack.indexOf(currentSquare)
                                    if (blackIdx != -1) {
                                        Piece(pieceModel = gameState.piecesBlack[blackIdx])
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val primaryPiece = animState.pieceToAnimate
            if (primaryPiece != null) {
                if (animState.moveIsValid()) {
                    // The animated piece is offset in grid cells from the board's top-left corner, so
                    // it travels in *view* coordinates. Feeding it raw board squares on a flipped board
                    // sent every piece to the mirrored square and back.
                    AnimatedChessPiece(
                        piece = primaryPiece,
                        from = boardToView(animState.animatePositionStart, playingWhite),
                        to = boardToView(animState.animatePositionEnd, playingWhite),
                        animationEnd = animationEnd
                    )
                    val secondaryPiece = animState.secondaryPiece
                    if (secondaryPiece != null) {
                        AnimatedChessPiece(
                            piece = secondaryPiece,
                            from = boardToView(animState.secondaryStart, playingWhite),
                            to = boardToView(animState.secondaryEnd, playingWhite),
                            animationEnd = {}
                        )
                    }
                } else {
                    error("Invalid move")
                }
            }
        },
    ) { measurables, constraints ->
        val board = measurables.first().measure(constraints)
        // Measure overlays from this frame's grid, without writing its size back to composition.
        val cellConstraints = Constraints.fixed(board.width / BOARD_SIZE, board.height / BOARD_SIZE)
        val pieces = measurables.drop(1).map { it.measure(cellConstraints) }
        layout(board.width, board.height) {
            board.place(0, 0)
            pieces.forEach { it.place(0, 0) }
        }
    }
}

@Composable
fun Piece(pieceModel: Piece) {
    Icon(
        painter = painterResource(pieceModel.asset()),
        tint = Color.Unspecified,
        contentDescription = pieceModel.name
    )
}

/**
 * A piece gliding from [from] to [to], both in *view* grid cells. Position is animated in cell
 * units and measured to one cell by [Board], so a resize mid-flight cannot strand it.
 * [animationEnd] fires once both axes have arrived.
 */
@Composable
fun AnimatedChessPiece(piece: Piece, from: Pair<Int, Int>, to: Pair<Int, Int>, animationEnd: () -> Unit) {
    // Re-keyed on `from`: a new move restarts from its own origin rather than wherever the last one ended.
    val row = remember(from) { Animatable(from.first.toFloat()) }
    val col = remember(from) { Animatable(from.second.toFloat()) }

    // The glide outlives the composition that launched it, so it reads the latest callback rather
    // than the one captured at launch.
    val currentTo by rememberUpdatedState(to)
    val currentAnimationEnd by rememberUpdatedState(animationEnd)
    LaunchedEffect(from) {
        val glide = tween<Float>(500)
        joinAll(
            launch { row.animateTo(currentTo.first.toFloat(), glide) },
            launch { col.animateTo(currentTo.second.toFloat(), glide) },
        )
        currentAnimationEnd()
    }

    Box(
        Modifier
            .layout { measurable, constraints ->
                val piece = measurable.measure(constraints)
                layout(piece.width, piece.height) {
                    piece.place(
                        (col.value * piece.width).roundToInt(),
                        (row.value * piece.height).roundToInt(),
                    )
                }
            }
            .zIndex(1f) // above the squares it passes over
    ) {
        Piece(pieceModel = piece)
    }
}

/**
 * Modal card used for the game-over and promotion prompts. Tapping outside calls
 * `onDismiss(false)`; the content decides what `true` means.
 */
@Composable
fun PopupWindow(onDismiss: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val scrollState = rememberScrollState()
    Dialog(onDismissRequest = { onDismiss(false) }) {
        Card(
            modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp),
            shape = RoundedCornerShape(25.dp),
        ) {
            // Scrolls rather than clips when the prompt is taller than a landscape phone.
            Column(
                Modifier
                    .padding(15.dp)
                    .verticalScroll(scrollState)
                    .wrapContentHeight(Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = { content() },
            )
        }
    }
}

@Composable
fun PromotionDialog(set: Set, onSelect: (PromotionType) -> Unit, onDismiss: () -> Unit) {
    PopupWindow(onDismiss = { onDismiss() }) {
        Text(stringResource(Res.string.promotion_prompt), style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.padding(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PromotionType.entries.forEach { type ->
                Box(
                    modifier = Modifier.size(56.dp).clickable { onSelect(type) }
                        .testTag("promotion_choice_${type.name}"),
                    contentAlignment = Alignment.Center
                ) { Piece(pieceModel = type.toPiece(set)) }
            }
        }
    }
}

@Composable
fun DrawOfferDialog(onAccept: () -> Unit, onDecline: () -> Unit) {
    PopupWindow(onDismiss = { onDecline() }) {
        Text(stringResource(Res.string.draw_offer_prompt), style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.padding(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onAccept, modifier = Modifier.testTag("draw_offer_accept")) {
                Text(stringResource(Res.string.accept_button))
            }
            Button(onClick = onDecline, modifier = Modifier.testTag("draw_offer_decline")) {
                Text(stringResource(Res.string.decline_button))
            }
        }
    }
}
