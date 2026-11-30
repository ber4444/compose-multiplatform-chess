package com.example.myapplication

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.unit.dp
import com.example.myapplication.persistence.AppSettings
import com.example.myapplication.persistence.CurrentGameStore
import com.example.myapplication.persistence.CurrentGameStoreSupport
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.asSnapshotSink
import com.example.myapplication.persistence.createSettings
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.example.myapplication.board3d.desktopBoard3DSupport
import com.example.myapplication.share.desktopPgnSharer
import com.example.myapplication.movecoach.MoveCoachManager
import com.example.myapplication.movecoach.MoveCoachUiState
import com.example.ondeviceai.AiAvailability
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.AiUserSetting
import com.example.ondeviceai.DefaultAiCoachOrchestrator
import com.example.ondeviceai.AiRoute
import com.example.ondeviceai.VendorRouteExecutor

/**
 * Load ONNX Runtime's dylibs from the app bundle when the build shipped them there (macOS; see
 * `syncDesktopFilamentBridgeResources`). Its default extracts them to a temp dir first, and inside
 * the Mac App Store sandbox that copy is quarantined and refused by dlopen. Must run before anything
 * touches `OrtEnvironment`; with the property unset ONNX Runtime keeps its default, so other
 * platforms and builds without the files are unaffected.
 */
private fun useBundledOnnxRuntime() {
    val resources = System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() } ?: return
    if (java.io.File(resources, System.mapLibraryName("onnxruntime")).isFile) {
        System.setProperty("onnxruntime.native.path", resources)
    }
}

fun main() {
    useBundledOnnxRuntime()
    chessApplication()
}

private fun chessApplication() = application {
    // One Settings backing store shared by AppSettings and the autosave store (Phase 2). `remember`
    // so a recomposition doesn't re-read disk mid-session.
    val settings = remember { createSettings("chess") }
    // Autosave + resume-later: load any saved game before constructing the VM so it seeds from it.
    val currentGameStore = remember { CurrentGameStore(settings) }
    val restoredState = remember { CurrentGameStoreSupport.loadInitialState(currentGameStore) }
    DisposableEffect(Unit) {
        if (restoredState.shouldClear) currentGameStore.clear()
        onDispose { }
    }
    val appSettings = remember { AppSettings(settings) }
    val gameHistory = remember { GameHistoryRepository(settings) }
    val pgnSharer = remember { desktopPgnSharer() }
    val viewModel = remember {
        // Seed the VM's runtime show3D + engine difficulty from the persisted settings.
        GameViewModel(
            restoredState.state,
            snapshotSink = currentGameStore.asSnapshotSink(),
            initialShow3D = appSettings.board3DEnabled.value,
            initialEngineDifficulty = appSettings.engineDifficulty.value,
        )
    }
    val board3D = remember { desktopBoard3DSupport() }

    // On-device Move Coach (LiteRT-LM). Gated behind CHESS_ENABLE_COACH=1 so the default
    // `./gradlew :app:run` workflow isn't forced into a ~347 MB model download — mirrors
    // Android's FLAG_DEBUGGABLE gate. When off the managers stay attached to a null
    // orchestrator and the coach panel stays Hidden (no behavior change vs. before).
    val moveCoachManager = remember {
        MoveCoachManager(viewModel, appSettings.engineDifficulty.value.name)
    }

    DisposableEffect(Unit) {
        val engine = DesktopStockfishEngine()
        var backfiller: com.example.myapplication.persistence.GameHistoryBackfiller? = null
        CoroutineScope(Dispatchers.IO).launch {
            if (engine.start()) {
                viewModel.attachEngine(engine)
                backfiller = com.example.myapplication.persistence.GameHistoryBackfiller(gameHistory, engine)
                backfiller?.start()
            } else {
                Logger.w("Main") { "Failed to start stockfish." }
                // Settle the engine seat anyway: the CPU fallback is the opponent now, and until
                // this runs the VM holds off starting it (see `engineAttachSettled`), which would
                // strand a game played as Black on White's move.
                viewModel.attachEngine(null)
            }
        }
        if (System.getenv("CHESS_ENABLE_COACH") == "1") {
            if (litertLmOnClasspath()) {
                attachMoveCoach(moveCoachManager)
            } else {
                // The Mac App Store build leaves LiteRT-LM out (app/build.gradle.kts), so the
                // variable can only reach it by mistake; the coach stays deterministic.
                Logger.w("Main") { "CHESS_ENABLE_COACH=1, but this build has no LiteRT-LM runtime." }
            }
        }
        onDispose {
            engine.close()
            backfiller?.stop()
            moveCoachManager.close()
            viewModel.close()
        }
    }

    // An installed Mac app (jpackage sets jpackage.app-version in its launcher config) opens in
    // native full screen: its own Space, menu bar hidden until hovered. Leaving it (green button,
    // or ctrl+cmd+F) falls back to the 800x900 window, which `./gradlew :app:run` keeps for
    // development. Not on Linux, where full screen is borderless with no standard way out.
    val packaged = remember {
        System.getProperty("jpackage.app-version") != null &&
            System.getProperty("os.name").orEmpty().startsWith("Mac")
    }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Chess",
        state = remember {
            WindowState(
                placement = if (packaged) WindowPlacement.Fullscreen else WindowPlacement.Floating,
                width = 800.dp,
                height = 900.dp,
            )
        }
    ) {
        AppRoot(
            viewModel = viewModel,
            settings = appSettings,
            board3D = board3D,
            gameHistory = gameHistory,
            pgnSharer = pgnSharer,
            moveCoachManager = moveCoachManager,
        )
    }
}

/**
 * Attach the on-device Move Coach orchestrator backed by LiteRT-LM
 * (`litertlm-jvm`). Mirrors `MainActivity.attachMoveCoach` on Android: builds the
 * default factory, warms it up (which downloads + loads the model on first launch),
 * then attaches [DefaultAiCoachOrchestrator] over
 * the same shared factory. The orchestrator is reused unchanged — only the
 * platform generator differs (see `:onDeviceAi` desktopMain).
 *
 * Failures (no native lib on Intel Mac, download error, model corruption, or the
 * litertlm-jvm 0.14.0 coroutines-bridge mismatch) are captured inside the
 * generator's `ensureInitialized` and surfaced via `status()`. Without the
 * `status()` check below, an init failure left the panel pinned on
 * `LoadingModel("Starting LiteRT-LM engine…")` forever — the orchestrator still
 * attached and would fall back to [com.example.ondeviceai.MoveCoachFallback] on the
 * first coached move, but the user saw an infinite spinner until then.
 *
 * Set `CHESS_COACH_DEBUG=1` to keep the panel showing the outcome (Ready/Error)
 * after load instead of hiding it; by default a successful load collapses the
 * panel back to Hidden so it doesn't sit empty until the first coached move.
 */
/** False in the Mac App Store build, which ships without LiteRT-LM (see app/build.gradle.kts). */
private fun litertLmOnClasspath(): Boolean =
    runCatching { Class.forName("com.google.ai.edge.litertlm.Engine", false, MoveCoachManager::class.java.classLoader) }
        .isSuccess

private fun attachMoveCoach(moveCoachManager: MoveCoachManager) {
    val debug = System.getenv("CHESS_COACH_DEBUG") == "1"

    moveCoachManager.setCoachModelState(
        MoveCoachUiState.LoadingModel(
            message = "Downloading Qwen3 0.6B model (first launch only, ~347 MB)…"
        )
    )

    CoroutineScope(Dispatchers.IO).launch {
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
        // awaitWarmup(), not warmup(): warmup() now returns as soon as the download *starts* (B18),
        // so status() immediately after would report Downloading and the Error branch below would
        // never run — leaving an init failure invisible behind a spinner. status() no longer
        // re-runs ensureInitialized(), so joining here is what surfaces initializationFailed.
        runCatching {
            (generator as? com.example.ondeviceai.litertlm.LitertLmTextGenerator)?.awaitWarmup()
                ?: generator?.warmup()
        }.onFailure { Logger.w("Main") { "LiteRT-LM warmup failed: ${it.message}" } }

        val status = generator?.status()
        Logger.i("Main") { "LiteRT-LM status after warmup: $status" }
        when (status) {
            is AiAvailability.Error -> {
                moveCoachManager.setCoachModelState(
                    MoveCoachUiState.Error("LiteRT-LM failed to load: ${status.message}")
                )
                return@launch
            }
            AiAvailability.Unavailable, AiAvailability.Busy, null -> {
                moveCoachManager.setCoachModelState(MoveCoachUiState.Unavailable())
                return@launch
            }
            AiAvailability.Available, is AiAvailability.Downloadable, is AiAvailability.Downloading -> {
                if (debug) {
                    moveCoachManager.setCoachModelState(
                        MoveCoachUiState.LoadingModel(message = "LiteRT-LM ready.")
                    )
                } else {
                    moveCoachManager.hideWindow()
                }
            }
        }

        val contextProvider: suspend () -> AiContextSnapshot = {
            AiContextSnapshot(
                availableLocalVendors = com.example.ondeviceai.probeAvailableLocalVendors(),
                isAppForegrounded = true,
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
}
