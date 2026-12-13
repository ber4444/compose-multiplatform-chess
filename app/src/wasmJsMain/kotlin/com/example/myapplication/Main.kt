package com.example.myapplication

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import androidx.compose.ui.ExperimentalComposeUiApi
import com.example.myapplication.persistence.AppSettings
import com.example.myapplication.persistence.CurrentGameStore
import com.example.myapplication.persistence.CurrentGameStoreSupport
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.asSnapshotSink
import com.example.myapplication.persistence.createSettings
import com.example.myapplication.share.wasmPgnSharer
import com.example.myapplication.movecoach.MoveCoachManager
import com.example.myapplication.movecoach.MoveCoachUiState
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.AiUserSetting
import com.example.ondeviceai.DefaultAiCoachOrchestrator
import com.example.ondeviceai.VendorRouteExecutor
import com.example.ondeviceai.AiRoute
import co.touchlab.kermit.Logger

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    document.title = "Chess"
    ComposeViewport(COMPOSE_TARGET_ID) {
        // A lost WebGL context leaves Compose's canvas blank for good (CMP-10898), so the page
        // reloads and resumes from the autosave below. Installed from inside the content because
        // ComposeViewport builds the shadow root holding its canvas asynchronously.
        DisposableEffect(Unit) {
            val stopListening = document.getElementById(COMPOSE_TARGET_ID)
                ?.let(::installWebGlContextLossRecovery)
            onDispose { stopListening?.invoke() }
        }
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
        val pgnSharer = remember { wasmPgnSharer() }
        val viewModel = remember {
            GameViewModel(
                restoredState.state,
                snapshotSink = currentGameStore.asSnapshotSink(),
                initialShow3D = appSettings.board3DEnabled.value,
                initialEngineDifficulty = appSettings.engineDifficulty.value,
            ).apply {
                playerSide = if (appSettings.playerSide.value == "BLACK") Set.BLACK else Set.WHITE
            }
        }
        var backfiller: com.example.myapplication.persistence.GameHistoryBackfiller? = null
        LaunchedEffect(Unit) {
            val engine = WasmStockfishEngine()
            if (engine.start()) {
                viewModel.attachEngine(engine)   // viewModel now owns engine.close()
                backfiller = com.example.myapplication.persistence.GameHistoryBackfiller(gameHistory, engine, viewModel.soloPaused)
                backfiller?.start()
            } else {
                Logger.w("Main") { "Stockfish wasm worker failed to start; using CPU fallback" }
                engine.close()
                // Settle the engine seat anyway: the CPU fallback is the opponent now, and until
                // this runs the VM holds off starting it (see `engineAttachSettled`), which would
                // strand a game played as Black on White's move.
                viewModel.attachEngine(null)
            }
        }

        // On-device Move Coach model (LiteRT-LM for Web). Gated behind ?coach=1 on the URL so
        // the default page load isn't forced into a ~2 GB model download (gemma-4-E2B-it-web).
        // When off no orchestrator is attached and the coach renders DeterministicCoach's line.
        // Requires WebGPU (Chrome/Edge); on Firefox/Safari the generator's status()
        // returns Unavailable and the orchestrator falls back to MoveCoachFallback.
        val moveCoachManager = remember {
            MoveCoachManager(viewModel, appSettings.engineDifficulty.value.name)
        }
        LaunchedEffect(Unit) {
            if (!isCoachEnabled()) return@LaunchedEffect
            attachMoveCoach(moveCoachManager)
        }
        DisposableEffect(Unit) {
            onDispose {
                backfiller?.stop()
                moveCoachManager.close()
                viewModel.close()
            }
        }

        AppRoot(
            viewModel = viewModel,
            settings = appSettings,
            board3D = com.example.myapplication.board3d.wasmBoard3DSupport(viewModel, appSettings),
            gameHistory = gameHistory,
            pgnSharer = pgnSharer,
            moveCoachManager = moveCoachManager,
            // Chat and the Opening Explainer are billed per request on the coach server; the web
            // page points at the mobile apps instead.
            aiAssistantsEnabled = false,
            webRendererChoice = true,
            belowBoard = { MobileAppLinks() },
        )
    }
}

/** The element in `index.html` that `ComposeViewport` renders into. */
private const val COMPOSE_TARGET_ID = "ComposeTarget"

/** `?coach=1` on the page URL opts in to the on-device coach. */
private fun isCoachEnabled(): Boolean =
    js("(new URLSearchParams(self.location.search)).get('coach') === '1'")

/**
 * Attach the on-device Move Coach orchestrator backed by LiteRT-LM
 * for Web. Mirrors `MainActivity.attachMoveCoach` (Android) and the desktop
 * `attachMoveCoach`: builds the default factory, warms it up (which probes WebGPU
 * and, if available, lazily loads the model + CDN module inside the worker), then
 * attaches the Move Coach orchestrator.
 *
 * On browsers without WebGPU the warmup surfaces an `AiAvailability.Unavailable`
 * status and the orchestrator routes every request to the deterministic
 * `MoveCoachFallback` — the panel still renders, just with the rule-based text.
 */
private suspend fun attachMoveCoach(moveCoachManager: MoveCoachManager) {
    moveCoachManager.setCoachModelState(
        MoveCoachUiState.LoadingModel(
            message = "Loading LiteRT-LM (WebGPU required, model ~2 GB)…"
        )
    )

    val executor = VendorRouteExecutor()
    val policy = com.example.ondeviceai.AiRoutePolicies.moveCoachOffline
    val context = com.example.ondeviceai.AiContextSnapshot(
        availableLocalVendors = com.example.ondeviceai.probeAvailableLocalVendors(),
        isAppForegrounded = true,
        userSetting = com.example.ondeviceai.AiUserSetting.OFFLINE_ONLY
    )
    val decision = com.example.ondeviceai.AiRoutePolicyDecider.decide(policy, context)
    val generator = (decision as? com.example.ondeviceai.AiRoutePolicyDecider.Decision.RunOnDevice)
        ?.let { executor.execute(it.route) }
    runCatching { generator?.warmup() }
        .onFailure { Logger.w("Main") { "LiteRT-LM warmup failed: ${it.message}" } }

    moveCoachManager.setCoachModelState(
        MoveCoachUiState.LoadingModel(message = "Starting LiteRT-LM engine…")
    )

    val contextProvider: suspend () -> AiContextSnapshot = {
        AiContextSnapshot(
            availableLocalVendors = com.example.ondeviceai.probeAvailableLocalVendors(),
            userSetting = AiUserSetting.OFFLINE_ONLY,
        )
    }

    moveCoachManager.attachCoachOrchestrator(
        DefaultAiCoachOrchestrator(
            executor = executor,
            contextProvider = contextProvider,
        )
    )
    moveCoachManager.hideWindow()
}
