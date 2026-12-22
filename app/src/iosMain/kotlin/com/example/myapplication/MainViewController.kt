package com.example.myapplication

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.UIKit.UIViewController
import com.example.myapplication.ui.theme.MyApplicationTheme
import androidx.compose.ui.unit.dp
import com.example.myapplication.persistence.AppSettings
import com.example.myapplication.persistence.CurrentGameStore
import com.example.myapplication.persistence.CurrentGameStoreSupport
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.asSnapshotSink
import com.example.myapplication.persistence.createSettings
import com.example.myapplication.share.iosPgnSharer
import com.example.myapplication.movecoach.MOVE_COACH_MODEL_ROLLOUT
import com.example.myapplication.movecoach.MoveCoachTelemetry
import com.example.myapplication.movecoach.appStoreReceiptName
import com.example.myapplication.movecoach.attachFoundationModelsCoach
import com.example.myapplication.movecoach.iosDistribution
import com.example.myapplication.movecoach.iosTelemetryBuild
import com.example.myapplication.movecoach.shouldAttachMoveCoachModel
import com.example.myapplication.movecoach.shouldSendCoachTelemetry
import com.example.myapplication.opening.OPENING_EXPLAINER_BASE_URL
import com.example.myapplication.opening.openingExplainerHttpClientEngine
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * iOS entry point. The engine is created and started on the Swift side
 * (StockfishChessEngine) and injected here, mirroring desktop Main.kt.
 * Pass null to play against the built-in CPU.
 *
 * The Move Coach shows DeterministicCoach's line at once and, where the phone has Apple
 * Intelligence, asks Foundation Models to phrase it ([MOVE_COACH_MODEL_ROLLOUT]). Release builds
 * report each request's timing and flow shape (no text, no position) to the coach server. Rules Q&A uses the Foundation Models provider registered by the Swift app when
 * that provider is available.
 *
 * [filamentFactory] is implemented by the Swift app target and hosts the Metal-native Filament
 * renderer. Keeping it injected mirrors the Stockfish engine bridge while leaving the Kotlin
 * framework independent from Filament's C++ xcframeworks.
 */
@OptIn(ExperimentalForeignApi::class)
fun MainViewController(
    engine: ChessEngine?,
    filamentFactory: com.example.myapplication.board3d.FilamentChessViewFactory,
): UIViewController = ComposeUIViewController {
    // One Settings backing store shared by AppSettings and the autosave store (Phase 2).
    val settings = remember { createSettings("chess") }
    val currentGameStore = remember { CurrentGameStore(settings) }
    val restoredState = remember { CurrentGameStoreSupport.loadInitialState(currentGameStore) }
    DisposableEffect(Unit) {
        if (restoredState.shouldClear) currentGameStore.clear()
        onDispose { }
    }
    val appSettings = remember { AppSettings(settings) }
    val gameHistory = remember { GameHistoryRepository(settings) }
    val pgnSharer = remember { iosPgnSharer() }
    val viewModel = remember {
        GameViewModel(
            restoredState.state,
            snapshotSink = currentGameStore.asSnapshotSink(),
            initialShow3D = appSettings.board3DEnabled.value,
            initialEngineDifficulty = appSettings.engineDifficulty.value,
        )
    }
    val moveCoachManager = remember {
        com.example.myapplication.movecoach.MoveCoachManager(
            gameViewModel = viewModel,
            engineDifficultyName = appSettings.engineDifficulty.value.name
        )
    }
    // Platform.isDebugBinary is the K/N equivalent of Android's FLAG_DEBUGGABLE, and what
    // AppRoot's `isDebug` reads.
    // The opt-in is scoped to this expression rather than the file or the module: the API is
    // experimental, and a module-wide opt-in would silently cover future uses that nobody
    // reviewed. There is no stable equivalent — Kotlin/Native exposes no other build-type probe.
    val debug = remember {
        @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
        kotlin.native.Platform.isDebugBinary
    }
    // Foundation Models behind the Move Coach, per MOVE_COACH_MODEL_ROLLOUT (IosMoveCoachModel.kt).
    LaunchedEffect(moveCoachManager) {
        val distribution = iosDistribution(debug, appStoreReceiptName())
        if (!shouldAttachMoveCoachModel(MOVE_COACH_MODEL_ROLLOUT, distribution)) return@LaunchedEffect
        // Nothing touches the model until the coach is switched on: with Use AI features off the
        // app must neither probe Apple Intelligence nor send a report. Once attached, switching
        // it off again stops every request at the VM gate (`viewModel.aiCoachEnabled`).
        combine(appSettings.aiFeaturesEnabled, appSettings.aiCoachEnabled) { features, coach -> features && coach }
            .first { it }
        val reportsWanted = shouldSendCoachTelemetry(
            distribution,
            debugOptIn = platform.posix.getenv("CHESS_COACH_TELEMETRY")?.toKString() == "1",
        )
        val telemetryClient = if (reportsWanted && OPENING_EXPLAINER_BASE_URL.isNotBlank()) {
            HttpClient(openingExplainerHttpClientEngine()) {
                install(ContentNegotiation) { json() }
                install(HttpTimeout) { requestTimeoutMillis = TELEMETRY_TIMEOUT_MS }
            }
        } else {
            null
        }
        try {
            attachFoundationModelsCoach(
                manager = moveCoachManager,
                telemetry = telemetryClient?.let { client ->
                    MoveCoachTelemetry(
                        httpClient = client,
                        baseUrl = OPENING_EXPLAINER_BASE_URL,
                        build = iosTelemetryBuild(distribution),
                        // This effect's own scope, kept alive below for as long as the screen is.
                        scope = this,
                        isAllowed = { appSettings.moveCoachActive },
                    )
                },
            )
            awaitCancellation()
        } finally {
            telemetryClient?.close()
        }
    }
    DisposableEffect(Unit) {
        viewModel.attachEngine(engine)

        // Testability hook for the simulator screenshot harness (tools/ios_3d_screenshot.sh): start
        // directly on the 3D board so it can be captured without a human tapping the toggle.
        if (platform.posix.getenv("CHESS_START_3D") != null) viewModel.setShow3D(true)
        
        var backfiller: com.example.myapplication.persistence.GameHistoryBackfiller? = null
        if (engine != null) {
            backfiller = com.example.myapplication.persistence.GameHistoryBackfiller(gameHistory, viewModel)
            backfiller.start()
        }
        
        onDispose {
            backfiller?.stop()
            moveCoachManager.close()
            viewModel.close() // also closes the attached engine and cancels coach job
        }
    }
    MyApplicationTheme {
        AppRoot(
            viewModel = viewModel,
            settings = appSettings,
            board3D = remember { com.example.myapplication.board3d.iosBoard3DSupport(filamentFactory) },
            gameHistory = gameHistory,
            pgnSharer = pgnSharer,
            moveCoachManager = moveCoachManager,
            switchTopPadding = (-16).dp,
            isDebug = debug,
        )
    }
}

private const val TELEMETRY_TIMEOUT_MS = 10_000L
