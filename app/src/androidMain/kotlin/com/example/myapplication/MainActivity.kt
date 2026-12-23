package com.example.myapplication

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.example.myapplication.persistence.AppSettings
import com.example.myapplication.persistence.CurrentGameStore
import com.example.myapplication.persistence.CurrentGameStoreSupport
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.asSnapshotSink
import com.example.myapplication.persistence.createSettings
import com.example.myapplication.share.androidPgnSharer
import android.content.pm.ApplicationInfo
import com.example.myapplication.movecoach.ANDROID_MOVE_COACH_ROLLOUT
import com.example.myapplication.movecoach.MoveCoachManager
import com.example.myapplication.movecoach.MoveCoachTelemetry
import com.example.myapplication.movecoach.androidDistribution
import com.example.myapplication.movecoach.androidTelemetryBuild
import com.example.myapplication.movecoach.androidThermalState
import com.example.myapplication.movecoach.attachGeminiNanoCoach
import com.example.myapplication.movecoach.installerPackageName
import com.example.myapplication.movecoach.shouldAttachAndroidMoveCoachModel
import com.example.myapplication.movecoach.shouldSendAndroidCoachTelemetry
import com.example.myapplication.opening.OPENING_EXPLAINER_BASE_URL
import com.example.myapplication.opening.openingExplainerHttpClientEngine
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.example.myapplication.bench.runAndroidBench
import com.example.myapplication.bench.runAndroidRulesQaBench
import com.example.myapplication.performance.chessStartupTrace
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val holder: AndroidGameViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!isDebug) {
            Logger.setMinSeverity(Severity.Assert)
        }

        if (isDebug && intent.hasExtra("bench_rules_qa_iterations")) {
            val iterations = intent.getIntExtra("bench_rules_qa_iterations", 1)
            val benchContext = applicationContext
            keepBenchInForeground()
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runAndroidRulesQaBench(benchContext, iterations)
                }
                finish()
            }
            return
        }

        if (isDebug && intent.hasExtra("bench_summary_iterations")) {
            val iterations = intent.getIntExtra("bench_summary_iterations", 1)
            val benchContext = applicationContext
            keepBenchInForeground()
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    com.example.myapplication.bench.runAndroidSummaryBench(benchContext, iterations)
                }
                finish()
            }
            return
        }

        if (isDebug && intent.hasExtra("bench_iterations")) {
            val iterations = intent.getIntExtra("bench_iterations", 1)
            val benchContext = applicationContext
            keepBenchInForeground()
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runAndroidBench(benchContext, iterations)
                    // Mirror the JSONL into the app's external files dir. `filesDir` needs `run-as`,
                    // which the remote-device tooling could not do — that is why an earlier run was read
                    // out of a deliberate crash. This path is plain `adb pull`.
                    runCatching {
                        val source = java.io.File(benchContext.filesDir, "bench/results.jsonl")
                        val target = java.io.File(benchContext.getExternalFilesDir(null), "bench/results.jsonl")
                        target.parentFile?.mkdirs()
                        source.copyTo(target, overwrite = true)
                        android.util.Log.i("AndroidBenchRunner", "bench results at ${target.absolutePath}")
                    }.onFailure { android.util.Log.w("AndroidBenchRunner", "could not mirror results", it) }
                }
                finish()
            }
            return
        }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(SYSTEM_BAR_SCRIM),
            navigationBarStyle = SystemBarStyle.dark(SYSTEM_BAR_SCRIM)
        )

        // Off the main thread, and once per holder rather than per Activity. Started inline it held
        // onCreate for ~340 ms of a 646 ms cold start (measured on an API 37 emulator) — the main
        // thread asleep on Stockfish's UCI handshake — and every rotation paid it again for an
        // engine identical to the one it replaced.
        val app = applicationContext
        holder.startEngine { createStockfishEngine(app) }
        // Once per holder, like the engine: a configuration change keeps the attached model, and
        // process death (which also restores a bundle, so `savedInstanceState` can't tell) gets a
        // new holder that attaches again.
        holder.attachMoveCoachModel(
            app = app,
            isDebug = isDebug,
            telemetryOptIn = isDebug && intent.getBooleanExtra(EXTRA_COACH_TELEMETRY, false),
        )

        // The holder's instance, not a new one: the model attach waits on its switches, and a
        // second AppSettings over the same store would never see Settings change them.
        val appSettings = holder.appSettings
        // PgnSharer needs the host Activity (for ACTION_SEND), so it's built here, not in the holder.
        val pgnSharer = androidPgnSharer(this)

        setContent {
            // Stable selectors for out-of-process profile journeys (also used by UIAutomator).
            Box(Modifier.semantics { testTagsAsResourceId = true }) {
            AppRoot(
                viewModel = holder.gameViewModel,
                settings = appSettings,
                board3D = androidx.compose.runtime.remember { com.example.myapplication.board3d.androidBoard3DSupport() },
                gameHistory = holder.gameHistory,
                pgnSharer = pgnSharer,
                moveCoachManager = holder.moveCoachManager,
                isDebug = isDebug,
            )
            }
        }
    }

    /**
     * Turns the screen on, shows over the keyguard, and holds both for the run.
     *
     * **AICore refuses to generate unless the calling app is in the foreground** — it fails the
     * request with `[ErrorCode 30] Background usage is blocked`, per row, in under a second, and the
     * orchestrator can only report it as an ordinary generation error. A `adb shell am start` on a
     * locked or sleeping device therefore produces a full JSONL of plausible-looking fallbacks that
     * measure nothing: it cost 3 rows of the first Game Summary run and all 12 of the second, and
     * `svc power stayon usb` does not prevent it because the keyguard, not the screen timeout, is
     * what stops the activity being resumed.
     *
     * Bench-only, so this never touches a shipped launch: callers sit behind `isDebug` plus a
     * bench intent extra.
     */
    private fun keepBenchInForeground() {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        // Only dismisses a swipe keyguard; a secured device still needs unlocking by hand, which the
        // run will make obvious rather than silently mis-measure.
        val keyguard = getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        // An unnecessary dismiss request can leave the framework's binder callback holding this
        // Activity after finish(), even when there was no keyguard to dismiss.
        if (keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(this, null)
        }
    }

    private fun createStockfishEngine(app: android.content.Context): ChessEngine? {
        val engine = StockfishEngine(
            nativeLibraryDir = app.applicationInfo.nativeLibraryDir,
            filesDir = app.filesDir,
            assetManager = app.assets,
            supportedAbis = Build.SUPPORTED_ABIS
        )
        return if (engine.isAvailable() && engine.start()) {
            Logger.i("MainActivity") { "Stockfish engine initialized successfully" }
            engine
        } else {
            Logger.w("MainActivity") { "Stockfish engine is unavailable" }
            null
        }
    }

    override fun onStart() {
        super.onStart()
        holder.isForeground = true
    }

    override fun onStop() {
        super.onStop()
        holder.isForeground = false
    }

    private companion object {
        private const val SYSTEM_BAR_SCRIM = 0x66000000

        /**
         * Debug builds only: `--ez coach_telemetry true` on `am start` makes this run send Move
         * Coach reports, as `CHESS_COACH_TELEMETRY=1` does on iOS. See `shouldSendAndroidCoachTelemetry`.
         */
        private const val EXTRA_COACH_TELEMETRY = "coach_telemetry"
    }
}

class AndroidGameViewModel : ViewModel() {
    @Volatile var isForeground: Boolean = true

    // Autosave + resume-later (Phase 2): the store is created once for the holder's lifetime
    // (survives config changes) and seeded into the VM. A saved game is loaded here so the VM
    // starts from the restored state; if the saved game was already over it's cleared and a fresh
    // game starts instead (CurrentGameStoreSupport.loadInitialState).
    private val settings = createSettings("chess")
    private val currentGameStore = CurrentGameStore(settings)
    private val restoredState = chessStartupTrace("Chess.restoreGame") {
        CurrentGameStoreSupport.loadInitialState(currentGameStore)
    }
    // Seed the VM's runtime show3D + engine difficulty from the persisted settings (first install:
    // 3D on, MEDIUM difficulty). The Activity hands this same instance to AppRoot, so a switch
    // flipped in Settings is seen here too (attachMoveCoachModel waits on two of them).
    val appSettings = chessStartupTrace("Chess.settings") { AppSettings(settings) }
    val gameViewModel = chessStartupTrace("Chess.createGameViewModel") {
        GameViewModel(
            restoredState.state,
            snapshotSink = currentGameStore.asSnapshotSink(),
            initialShow3D = appSettings.board3DEnabled.value,
            initialEngineDifficulty = appSettings.engineDifficulty.value,
        ).apply {
            aiCoachEnabled = appSettings.moveCoachActive
        }
    }

    val moveCoachManager = MoveCoachManager(
        gameViewModel = gameViewModel,
        engineDifficultyName = appSettings.engineDifficulty.value.name
    )


    // Phase 3: saved-games history lives on the same Settings backing store, owned by the holder so
    // it survives config changes (and is observed by the History screen across recompositions).
    val gameHistory = chessStartupTrace("Chess.loadHistory") { GameHistoryRepository(settings) }

    private var backfiller: com.example.myapplication.persistence.GameHistoryBackfiller? = null

    init {
        if (restoredState.shouldClear) currentGameStore.clear()
    }

    private var engineStartRequested = false
    private var cleared = false

    /**
     * Starts the engine on [Dispatchers.IO] on the first call and does nothing on later ones, so a
     * recreated Activity keeps the engine this holder already owns. Until it lands the VM holds the
     * opponent back (`engineAttachSettled`) and the Hint button stays hidden, which is the same
     * contract the desktop and web entry points already run under.
     */
    fun startEngine(create: () -> ChessEngine?) {
        if (engineStartRequested) return
        engineStartRequested = true
        viewModelScope.launch(Dispatchers.IO) {
            val engine = chessStartupTrace("Chess.startStockfish") { create() }
            // NonCancellable: a holder cleared mid-start still owns the process it just spawned.
            withContext(NonCancellable + Dispatchers.Main) {
                if (cleared) engine?.close() else attachEngine(engine)
            }
        }
    }

    private var moveCoachModelRequested = false

    /**
     * Puts Gemini Nano behind the Move Coach, per [ANDROID_MOVE_COACH_ROLLOUT]
     * (`AndroidMoveCoachPolicy.kt`), once per holder. The panel keeps showing the deterministic line
     * until a model is attached, and on any device where none is.
     *
     * **Nothing touches ML Kit until the coach is switched on.** With *Use AI features* or the coach
     * off, the app must not call ML Kit (which reports diagnostics to Google), prompt a model
     * download, or send a report. So the attach waits for both switches. If either goes off before
     * the model is ready, the attempt is cancelled, along with any download it is waiting on, and
     * switching back on tries again. Once attached, switching off stops every request at the VM
     * gate (`gameViewModel.aiCoachEnabled`), and reports check the switches again when they send.
     */
    fun attachMoveCoachModel(app: Context, isDebug: Boolean, telemetryOptIn: Boolean) {
        if (moveCoachModelRequested) return
        moveCoachModelRequested = true
        val coachSwitchedOn = combine(appSettings.aiFeaturesEnabled, appSettings.aiCoachEnabled) { features, coach ->
            features && coach
        }.distinctUntilChanged()

        viewModelScope.launch {
            // PackageManager calls, so off the main thread: this is called from onCreate, and the
            // attach used to cost cold start nothing.
            val (distribution, build) = withContext(Dispatchers.IO) {
                val distribution = androidDistribution(isDebug, installerPackageName(app))
                distribution to androidTelemetryBuild(app, distribution)
            }
            if (!shouldAttachAndroidMoveCoachModel(ANDROID_MOVE_COACH_ROLLOUT, distribution)) return@launch
            val reportsWanted = shouldSendAndroidCoachTelemetry(distribution, telemetryOptIn) &&
                OPENING_EXPLAINER_BASE_URL.isNotBlank()
            var telemetryClient: HttpClient? = null
            try {
                var attached = false
                coachSwitchedOn.collectLatest { on ->
                    if (!on || attached) return@collectLatest
                    if (reportsWanted && telemetryClient == null) {
                        telemetryClient = HttpClient(openingExplainerHttpClientEngine()) {
                            install(ContentNegotiation) { json() }
                            install(HttpTimeout) { requestTimeoutMillis = TELEMETRY_TIMEOUT_MS }
                        }
                    }
                    attached = attachGeminiNanoCoach(
                        manager = moveCoachManager,
                        telemetry = telemetryClient?.let { client ->
                            MoveCoachTelemetry(
                                httpClient = client,
                                baseUrl = OPENING_EXPLAINER_BASE_URL,
                                build = build,
                                // The holder's scope, so a report outlives a switch toggle.
                                scope = viewModelScope,
                                isAllowed = { appSettings.moveCoachActive },
                            )
                        },
                        isForegrounded = { isForeground },
                        thermalState = { androidThermalState(app) },
                    )
                    Logger.i("MainActivity") { "Gemini Nano move coach attached: $attached" }
                }
            } finally {
                telemetryClient?.close()
            }
        }
    }

    private fun attachEngine(engine: ChessEngine?) {
        gameViewModel.attachEngine(engine)
        backfiller?.stop()
        if (engine != null) {
            backfiller = com.example.myapplication.persistence.GameHistoryBackfiller(gameHistory, gameViewModel)
            backfiller?.start()
        }
    }

    override fun onCleared() {
        super.onCleared()
        cleared = true
        moveCoachManager.close()
        gameViewModel.close()
        backfiller?.stop()
    }
}

private const val TELEMETRY_TIMEOUT_MS = 10_000L
