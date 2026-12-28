# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project overview

Compose Multiplatform chess app (Kotlin 2.4.x, Compose Multiplatform 1.13.x) targeting Android, iOS, Linux desktop, macOS desktop, and Web (Wasm). The player picks a side in Settings (`GameViewModel.playerSide`, default White); the other side — `engineSide` — is played by Maia-3 by default where a Maia runtime exists, or by Stockfish if picked in Settings → Opponent, with a simple built-in CPU algorithm as the last fallback (see [Engine architecture](#engine-architecture)). Beyond the game there are two other large subsystems: the 3D board (per-platform Filament backends) and five AI coaching surfaces (three on-device, two cloud-routed through the `:server` module) — see [AI features](#ai-features).

## Commands

```bash
./gradlew test                                  # shared unit tests across targets
./gradlew :app:desktopTest --tests "com.example.myapplication.MoveTest"   # single test class (fastest iteration)
./gradlew :chess-core:check :ondeviceai:check :coachapi:check              # core + AI module suites (all targets)
./gradlew :server:test                          # cloud-AI service tests (Testcontainers Postgres; skips without Docker)
./gradlew :server:verifyCorpus                  # verifies the legacy seeded Postgres corpus (requires DATABASE_URL)
./gradlew :evals:run                            # AI eval gate (grounding gates; routing/fluency scored); rewrites evals/scorecard.md
EVAL_CALIBRATION=1 ./gradlew :evals:run         # + per-route reading-grade distributions (recalibrating FluencySurface bounds)
./gradlew :chess-core:desktopTest --tests "*Perft*"                        # perft gate (canonical counts + Stockfish cross-check)
./gradlew :androidApp:assembleDebug :androidApp:installDebug              # build + install Android app
./gradlew :app:run                              # launch desktop app (needs system stockfish installed)
./gradlew :app:wasmJsBrowserDevelopmentRun      # run web target
./gradlew :app:wasmJsBrowserDevelopmentWebpack  # build web dev bundle without dev server
tools/deploy_web.sh                             # build the production web bundle and deploy it to Fly.io (app compose-chess-web, web/fly.toml); also run weekly by web-release.yml
./gradlew :app:connectedAndroidDeviceTest       # Android UI tests (needs device/emulator)
./gradlew :app:iosSimulatorArm64Test            # iOS Compose UI tests
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug -destination "platform=iOS Simulator,name=iPhone 17" CODE_SIGNING_ALLOWED=NO test # iOS Swift tests
./gradlew :app:desktopTest --tests "*board3d*"  # run 3D desktop tests (DesktopRendererSmokeTest writes build/chess3d-*.png to eyeball)
tools/fetch_filament_desktop.sh                 # fetch gitignored desktop Filament headers/libs for native bridge builds
tools/fetch_filament_ios.sh                     # fetch the gitignored iOS Filament xcframeworks + KTX assets once per clone (iOS builds need macOS and Xcode 26+)
tools/ios_3d_screenshot.sh                      # screenshot the real iOS 3D board in a booted sim -> build/ios-3d-screenshot.png
tools/verify_opening_retrieval.sh               # smoke-test the DEPLOYED opening explainer: 8 openings, asserts returned ECO matches
./gradlew :androidApp:connectedDebugAndroidTest # LeakCanary leak tests (ActivityLeakTest, BenchmarkLeakTest); needs device/emulator
./gradlew :androidApp:generateBaselineProfile   # regenerate the checked-in baseline + startup profiles (API 33+ device/emulator)
```

When an Android SDK path is needed, use the Android CLI first: `android info sdk`.
It reports `/Users/presence/Library/Android/sdk` on the macOS host and `/media/presence/SECOND/Android/Sdk` on the Linux one; prefer the CLI result over guessing or hard-coding `ANDROID_HOME`.
Gradle reads `sdk.dir` from the gitignored `local.properties`; if an Android task fails with "SDK location not found", that key is missing or stale (e.g. carrying the other host's path) — fix it there rather than exporting `ANDROID_HOME` per invocation.

Verifying the iOS Filament/Metal 3D *look* can't be done from a unit test — the Metal-backed `UIKitView` needs the real app/simulator rendering stack, which the headless `simctl spawn` Kotlin/Native test runner cannot provide. Use `tools/ios_3d_screenshot.sh` instead: it launches the real app with `CHESS_START_3D=1` (read in `MainViewController`) so it opens directly on the 3D board, then captures via `simctl io screenshot`.

CI (`.github/workflows/android-tests.yml`) builds every target with:

```bash
./gradlew :chess-core:check :ondeviceai:check :coachapi:check :perft-mcp:test :androidApp:assembleDebug :app:assembleAndroidDeviceTest :app:check :app:desktopJar :app:packageDistributionForCurrentOS :app:wasmJsBrowserDistribution
```

The Linux desktop/Wasm checks and Android device tests run in parallel jobs. The Android job
builds `:androidApp:assembleDebug :androidApp:assembleDebugAndroidTest :app:assembleAndroidDeviceTest`
before starting the API 35 emulator, then runs both `:app:connectedAndroidDeviceTest` and
`:androidApp:connectedDebugAndroidTest` (excluding only the existing `Filament3D` leak tests).
`tools/ci/run_android_device_tests.py` owns the emulator and its logs, bounds boot/tests/shutdown,
and cleans up on cancellation; `tools/ci/test_android_device_runner.py` tests those failure paths
without an SDK. The original combined check name is retained by an aggregate gate that requires
both jobs to succeed. A change isn't done until the command above passes — it covers Android,
desktop, and wasm. A second job (`apple`) builds the iOS/macOS
targets and runs `:app:iosSimulatorArm64Test :ondeviceai:iosSimulatorArm64Test
:coachapi:iosSimulatorArm64Test :app:desktopTest :chess-core:desktopTest` plus the `iosApp` xcodebuild
tests; a nightly job runs the deep perft tier. If GitHub never assigns an `xcode-27` runner,
`apple-runner-fallback.yml` reruns the job once, and a second attempt runs on `macos-26` (Xcode 26). Touching AI code also triggers
`.github/workflows/ai-coach-evals.yml`, which runs `:server:test` (Testcontainers Postgres) and
`:evals:run`, and fails on any grounding violation. **`:server:test` runs only there** — the main
workflow never references `:server:`, so a server change that skips this workflow's path filter is
untested. The job also fails if `OpeningRetrievalGroundingTest` *skipped* rather than ran: it is
`@Testcontainers(disabledWithoutDocker = true)`, so a runner without Docker would otherwise go
green with the retrieval gate never executing.

**Releases are weekly, Monday morning UTC** (`docs/mobile-releases.md`): the GitHub Actions workflows at 06:23, off the hour because GitHub delays and drops top-of-hour schedules. **`app-release.yml` owns the schedule and the version name** for the three store builds: it bumps the minor part of the newest `vMAJOR.MINOR.PATCH` tag (`tools/release/app_version.py`, tested by `python3 -m unittest discover -s tools/release`), calls `android-play-internal.yml`, `ios-testflight.yml` and `macos-testflight.yml` as reusable workflows with it (Android `versionName` and macOS `packageVersion` via `-PappVersionName`, iOS `MARKETING_VERSION` via xcargs), then tags `v<version>` and publishes a GitHub release once any store accepted the upload. **The two Apple builds are published automatically**: `app-release.yml` passes `app_store_review: true`, so each new version is submitted for App Store review and released on approval, replacing last week's if it is still waiting; a store workflow's own **Run workflow** only uploads, because it reuses a version name that is usually already live. Google Play is the same: `production: true` makes the weekly bundle a Production release, live after Google's review (managed publishing is off), while a one-off run goes to Internal testing; the Play service account needs the *Release to production* permission for it. A scheduled run with no commit since the newest tag ships nothing. Never bump `appVersionName` in `gradle.properties` or `MARKETING_VERSION` by hand: they are local defaults only. The store workflows have no schedule of their own; their one-off **Run workflow** reuses the newest tag's version. Web deploys (`web-release.yml`'s `web` job) and coach-server deploys (`server-deploy.yml`, manual, needs `FLY_SERVER_API_TOKEN`) are recorded as GitHub deployments to the `web` and `server` environments. iOS and Android ship from `ios-testflight.yml` and `android-play-internal.yml`, which replaced Codemagic in #210 and run the same open-source `codemagic-cli-tools` steps; `codemagic.yaml` is gone. `macos-testflight.yml` ships the Mac App Store build. A PR that
changes either of the two mobile workflow files gets a build-only run of it, since
`workflow_dispatch` only reaches workflows already on `main`. `.github/workflows/web-release.yml` ships the web build (`tools/deploy_web.sh`
with the `FLY_API_TOKEN` secret, then checks the live `app.js` matches the one it built) and the
privacy policy. **The privacy policy's source is `docs/store/privacy-policy.html` on `main`.** The job
copies it to `index.html` on the orphan `gh-pages` branch that GitHub Pages serves, also on every
merge that changes it; a commit made on `gh-pages` directly is overwritten by the next run.

## Module and source-set structure

Nine Gradle projects. The five KMP ones carry the app; the rest are JVM-only tooling/services, plus one Android test-only module (`:macrobenchmark`):

> **Gradle path gotcha** — `settings.gradle.kts` includes the two AI modules as **lowercase**
> `:ondeviceai` / `:coachapi` (with `projectDir` overrides to the camelCase directories). CI uses the
> lowercase paths; camelCase (`:onDeviceAi:…`) only works via Gradle's case-insensitive name
> matching. Prefer the lowercase form in scripts and workflows.

- `:chess-core` — the Compose-free, platform-agnostic chess engine core: all game rules, FEN/UCI/SAN/PGN converters, `GameViewModel`, the per-move assessment layer (`MoveAssessment`/`MoveAssessor`/`MotifDetector` + `movecoach/DeterministicCoach`), and the pure-Kotlin 3D-board math/scene mapping. Targets: `android`, `jvm("desktop")`, `iosArm64`, `iosSimulatorArm64`, `js(IR)`, `wasmJs`. Published to GitHub Packages as `io.github.ber4444:chess-core` (see `.github/workflows/publish-chess-core.yml`) so the React Native repo `ber4444/react-native-kotlin-multiplatform-chess` can consume it with zero Kotlin duplication. Boundary rules — **no Compose** (no `androidx.compose.*`, no `DrawableResource`, no `@Composable`, no `@Immutable`), **no russhwolf/Settings**, **no `java.lang.Process`**, no platform glue. This is the single source of truth for chess logic.
- `:app` — KMP library holding all UI, platform glue, and resources. Depends on `:chess-core` via `api(project(":chess-core"))`. Targets: `android` (via `com.android.kotlin.multiplatform.library` plugin), `jvm("desktop")`, `iosArm64`, `iosSimulatorArm64`, `wasmJs`.
- `threejs-renderer/` — reusable JavaScript chessboard renderer, imported by Compose Wasm and the React Native web target. It owns scene/assets and incremental updates while each host owns its canvas (including its size: never call Three.js `setSize`/`setPixelRatio` there), WebGL context, framebuffer, and render loop. The scene string is a versioned contract pinned by `threejs-renderer/test/fixtures/scene-v1.txt` on both sides; `docs/threejs-renderer.md` has the GL-state, context-loss and profile rules. Published as `@ber4444/chess-three-renderer` to GitHub Packages' npm registry by `.github/workflows/publish-chess-three-renderer.yml`; `chess-three-renderer-v*` tags drive releases. Consumers need a PAT with `read:packages`. Tests: `cd threejs-renderer && npm ci && npm test` (node) and `npm run test:browser` (browser smoke); `.github/workflows/threejs-renderer.yml` runs both on changes to the package, `chess.glb` or the `papermill_*.hdr` maps.
- `:androidApp` — thin Android application wrapper (manifest, launcher icons) that depends on `:app`.
- `:onDeviceAi` — AI orchestration for all five surfaces (move coach, game summary, rules Q&A, opening explainer, position chat) plus the route policy. On-device generation lives behind its `OnDeviceTextGenerator` seam; the two cloud surfaces keep only their orchestrators here and take an injected client. Targets: `android`, `jvm("desktop")`, `iosArm64`, `iosSimulatorArm64`, `js(IR)`, `wasmJs`. Published to GitHub Packages as `io.github.ber4444:onDeviceAi` alongside `:coachApi` (see `.github/workflows/publish-on-device-ai.yml`) so the React Native repo can consume it. Has `api(project(":coachApi"))` — coachApi types leak into `OpeningExplainer.kt`'s public signatures, so both artifacts move in lockstep under one `on-device-ai-v*` tag.
- `:coachApi` — serialization-only KMP wire models (opening-explain request/response, `PositionChatRequest`, `ChatTurn`, `ChatStreamEvent`) shared by `:onDeviceAi`, `:app`, and the JVM `:server`. Published as `io.github.ber4444:coachApi`. Targets mirror `:onDeviceAi`.
- `:server` — JVM-only Ktor cloud-AI service: `POST /v1/openings/explain` (one-shot) and `POST /v1/positions/chat/stream` (SSE), both over one in-process corpus with book-first BM25 retrieval, plus `POST`/`GET /v1/telemetry/move-coach` for the iOS coach's performance reports (see the iOS backend note under *AI features*). **There is no database in the request path.** Deterministic template composers by default; the provider-LLM composers are opt-in via `COACH_LLM_*` env vars and always validated + fallback-guarded. Deployed to Fly.io (see `server/README.md`). **`server/openapi.yaml` is hand-written on purpose** — a spec generated from the routing tree cannot detect server drift, because it *is* the server. `OpenApiContractTest` validates real responses against it; keep the spec independent of the code it checks. **Retrieval is book-first, not embedding-first** — see [Cloud retrieval](#cloud-retrieval).
  - **Chat Diagnostics:** The chat stream emits a client-visible `Diagnostics` event (carrying `CloudDiagnostics`) immediately before terminating with `Done` or `Fallback`. For debugging, `COACH_DIAGNOSTICS_RAW=1` includes the full unparsed model output (capped at 4000 chars) in this event. The `finishReason` differentiates success (`completed`), validation vetoes (`validation_rejected`, or `provider_empty` if the model produced no text), and HTTP errors (`provider_failed`).
  - **Three spend rails, and only the third bounds the bill.** `ProviderCostBudget` caps one
    request (`COACH_LLM_MAX_USD_CENTS`, 1.5c) and `FixedWindowRateLimiter` caps one caller
    (30/min per IP); multiplied, that is ~$27/hour from a single IP on an unauthenticated endpoint,
    with no cap at all on the total across IPs. `SpendLedger` (`SpendLedger.kt`) is the aggregate
    rail: `COACH_LLM_MAX_USD_CENTS_PER_DAY` (default 250c), reserved before each provider call at
    the *same* expected cost the per-request gate prices (`ProviderCostBudget.expectedUsdCents` —
    one definition, so the two cannot drift) and settled afterwards against reported usage. Chat
    gets usage only because its streaming request sends `stream_options.include_usage`: without
    it Gemini streams none, and every chat keeps the full expected charge (`ChatUsageSettlementTest`
    pins this). A turn with no usage, or a stream cut before `[DONE]`, keeps its reservation. Three
    things are load-bearing: **`main` builds exactly one ledger** and passes it to both
    `defaultDependencies` and `defaultChatDependencies` — the same one-instance rule as
    `RetrievalRuntime`, for the same reason (two half-caps over one provider bill is not the cap the
    operator configured); the refusal is **its own** `ComposeAttempt.LedgerExhausted` and
    `finishReason = "budget_exhausted"`, never folded into `BudgetRejected`, because a mis-sized
    price and an active abuse incident are different incidents; and refusals are logged **first and
    every hundredth** (`SpendLedger.isLoggableRefusal`), since the traffic that exhausts a daily cap
    would otherwise make the log the outage. `0` is a valid cap and means spend nothing — a kill
    switch that needs no redeploy or key rotation. In-process and non-durable by choice: the machine
    scales to zero, and a durable ledger would need the database this service no longer has.
    Attestation (Play Integrity / App Attest / Turnstile) is the *other* half of this problem and is
    still not implemented — it could cover three client targets, but the desktop JVM build has no
    attestation primitive and ships the base URL inside its own jar.
  - **Lazy Retrieval:** The chat route's `retrieve()` runs lazily within the SSE flow; a failure here terminates the stream by emitting a terminal `error` event rather than failing the initial POST. (The cause used to be a database timeout; retrieval is in-process now, so any retrieval failure is reported within the stream.)
- `:evals` — JVM-only rule-based eval harness; regenerates `evals/scorecard.md` and fails on grounding regression. Also scores two non-gating columns: `FluencyScorer` (Flesch-Kincaid + three tone rules, bounds calibrated **per surface** against that surface's own deterministic composer — see `docs/benchmarks/on-device-ai/fluency-calibration.md`; the grades are ordinal, not real US grade levels) and `RouterEvalSuite` (the `route-selection` row: four named invariants swept over the full context grid, with a mutation test that injects a broken decider and asserts the sweep goes red). `DeviceRunScorer` (`./gradlew :evals:scoreDeviceRun -Pfile=…`) ingests an `AndroidBenchRunner` `results.jsonl` so a phone run is scored by *this* scorer rather than a second one written next to the data; it rebuilds each row's `MoveCoachRequest` from the facts the row recorded and **cross-checks every verdict against the device's own validator result** — a non-empty `disagreements` list means the JSONL schema and the runner have drifted. It also reports end-to-end move latency (per-case Stockfish assessment + routing + first text/complete) from the `assessmentMs`/`routeStartMs`/`routeDecidedMs` columns, n/a on older runs, and maps each fallback reason to the `FallbackPresentation` state the app shows. The Layer 4 audit is `./gradlew :evals:exportAuditPack -Pfile=… -Psurface=…`, then Claude fills the blind sheet from its rubric, then `:evals:scoreAudit` (ship bar of ≥100 reviewed rows; see `docs/evaluation-layers.md`). The owner does not hand-audit: Claude's review is the gate, and the reviewer must not be the model under test. Deliberately **not** a `scorecard.md` row: every row there re-runs in CI, and this one needs a specific phone and ~13 minutes. The OPTIONAL `deployed-cloud` row is grounded in the passages **each response returned** (`EvalScorer.scoreOpeningAgainstReturnedPassages`): it requires only the expected concepts those passages support and counts the rest in the row's note. This is deliberate and is not a loosened gate. The golden labels come from the board (`evals/golden/label_concepts.py`), not from the corpus, so some stay unsupported; `BookRetrievalEvalTest` pins how many. It also counts cited book lines that are off the board, as a non-gating retrieval signal. **Routing eval scaffolding lives here, never in `:onDeviceAi`** — that module is published to the RN consumer, so eval types there become public API. Gated in CI by `.github/workflows/ai-coach-evals.yml` on changes to `:onDeviceAi`, `:coachApi`, `:server`, `:evals`, or `app/src/**/{opening,chat}/**`.
- `:perft-mcp` — JVM-only stdio MCP server exposing the perft rig as agent tools. No dependency on `:app`/`:chess-core` (shells out to gradle + stockfish).
- `:macrobenchmark` — `com.android.test` module holding `IdlePowerBenchmark`, which counts `Choreographer#doFrame` slices (plus power rails where the device has ODPM channels) over a 10 s window with the 3D board visible and untouched. It targets `:androidApp`'s **`benchmark`** build type — non-debuggable and profileable, so the numbers come from a release-shaped build rather than a debug one — and is **not** in any CI workflow: it needs a physical device, and an emulator's frame rate measures the host. Run it with `./gradlew :macrobenchmark:connectedBenchmarkReleaseAndroidTest` (the `androidx.baselineprofile` plugin renamed the variants: the plain `connectedBenchmarkAndroidTest` no longer exists); `tools/fetch_perfetto.sh` fetches `trace_processor_shell` for querying the resulting traces. `FrameTimingMetric` and `startActivityAndWait` do **not** work against this app (SceneView draws through Filament's own threads into a `SurfaceView`, so there are no HWUI RenderThread frames at all) — see the class KDoc before adding either back.
  The module also holds `BaselineProfileGenerator` (journeys in `ChessJourneys.kt`; `startup` feeds the startup profile, `boardAndNavigation` only the baseline profile) and `StartupBenchmark` (cold start, uncompiled vs. profile-required). `:androidApp:generateBaselineProfile` writes `androidApp/src/main/generated/baselineProfiles/{baseline,startup}-prof.txt` (`mergeIntoMain = true`), which are **checked in** so normal and CI builds need no device. Regenerate them after a large UI or startup change. The journeys find nodes by test tag via `testTagsAsResourceId`, which `MainActivity` sets on the root, and Reset always opens a confirmation dialog that hides the board from UiAutomator until it is answered (`ChessJourneys.resetGame()`). The library refuses to benchmark on an emulator, and the module deliberately does not suppress that; for a diagnostic emulator run, pass `-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR` on the command line and do not quote the numbers as device performance.
  `chessStartupTrace` (`app/src/androidMain/.../performance/ChessTrace.kt`) records the `Chess.*` startup sections through plain `android.os.Trace`. **`androidx.tracing:tracing-wire` was tried and removed** (2026-11-01). Its startup initializer pre-allocated about 4 MiB of pooled trace objects (`Frame`, `MetadataEntry`, `AttributeEntry`, 32,768 each) in every process, profiler attached or not, and cost 5–17 ms of `bindApplication`. Don't re-add it without a reason that outweighs that.
  Measured on a Pixel 7a (API 37), the baseline profile cuts cold-start time to first frame from a median of 135 ms to 119 ms and JIT work from 44 ms to 4 ms. The largest remaining startup cost is the 3D board's first composition (about 210 ms on the main thread). CPU sampling splits it between `AndroidBoard3D`'s own `createInstancedModel` call and SceneView's `rememberEngine` (EGL context) and `rememberModelLoader` (ubershader provider), all running synchronously during composition. SceneView's half is addressed upstream: sceneview 4.66's `EngineWarmUp` (sceneview/sceneview#4900, written for this app) prepares Filament's libraries, the EGL context and gltfio's texture tables on its own thread. `ChessApplication.onCreate` starts it **only when the 3D board is enabled**: the board is then the first screen, and a launch that never shows 3D would pay ~60–80 ms of CPU and an EGL context for nothing. Measured here on a Pixel 7a (benchmark build, speed-profile, 5 cold starts each, 2026-11-04): the board's frame went from a median of 245 to 192 ms and now ends 409 ms after launch instead of 463 ms, with no overlap between the two sets of runs. Time to first frame rose from 134 to 147 ms, because the warm-up thread competes with the rest of startup. Upstream's release notes report the same trade-off (Pixel 10 Pro XL: board frame 194 → 151 ms, time to first frame 134 → 149 ms). Our own instancing (`createInstancedModel`) still runs in composition.
  **The numbers above predate the phone's Android 17 beta, and don't compare a new run against them.** On 2026-11-30 the same Pixel 7a (build DP11.261030.003) measured the very commit those numbers came from, `d55eb143`, at 199 ms time to first frame with the profile and 242 ms uncompiled (5 runs each). Current `main` measured 209 and 238 ms, with every range overlapping. The ~50 ms gap is the phone, not the code. To check for a startup regression, measure a reference commit on the same day and phone. On this OS, `StartupBenchmark` needs **`androidx.benchmark` 1.6.0-alpha02 or later**: 1.5.0's bundled on-device trace processor (Perfetto v56) cannot load these traces. It aborts with "Field state is re-introduced with different type", which surfaces as "no such table: slice" in `StartupTimingQuery`. Perfetto v57 and later reads them. The library's `StartupTimingMetric` and a host `trace_processor_shell` query (`android_startup_time_to_display`) gave identical time-to-first-frame values on the same traces.

`gradle.properties` sets `kotlin.mpp.applyDefaultHierarchyTemplate=false`, so the source-set hierarchy is manual. The KMP module graph is organized as follows:

```text
chess-core commonMain            (pure Kotlin; published as io.github.ber4444:chess-core)

coachApi commonMain              (serialization-only wire models; published as io.github.ber4444:coachApi)

onDeviceAi commonMain            (on-device AI orchestration; published as io.github.ber4444:onDeviceAi)
 ├── androidMain                 (ML Kit/AICore — Gemini Nano; the app attaches it to the Move Coach where the FULL model is ready)
 ├── desktopMain                 (no model: the Qwen3/LiteRT-LM coach was removed in 2026-11)
 ├── iosMain                     (Foundation Models)
 ├── wasmJsMain                  (LiteRT-LM for Web `@litert-lm/core` via module worker; gated by `?coach=1`; WebGPU-only)
 └── jsMain                      (deterministic fallback — the target the RN port consumes)

:app commonMain
 ├── jvmCommonMain
 │    ├── androidMain
 │    └── desktopMain
 ├── wasmJsMain
 └── iosMain
```

A custom intermediate source set `jvmCommonMain` sits between `commonMain` and the two JVM-backed targets (`androidMain`, `desktopMain`); it holds process/IO code that can't live in commonMain (Wasm has no `java.lang.Process`). `iosMain` dependsOn commonMain holding `MainViewController`; `iosSimulatorArm64Test` holds Compose UI tests; `iosApp/` Xcode project is generated using XcodeGen (`project.yml` as source of truth — regenerate with `xcodegen generate`).

Application ID is `io.github.ber4444.chess` (renamed for store eligibility in §0.3). All Kotlin source code uses package `com.example.myapplication` even though the project is named `game`. Generated compose resources class is `game.app.generated.resources`.

### chess-core ↔ :app boundary (do not re-couple)

The core was extracted from `:app` with three deliberate seams. **Do not undo them** — they keep the core publishable as a Compose-free artifact:

- **Piece drawables** — the `Piece` interface has **no** `asset` field. `:app` resolves a piece's 2D drawable via the `Piece.asset()` extension in `app/src/commonMain/.../PieceAssets.kt` (it returns a `DrawableResource`). The core must never reference `DrawableResource` / `Res.drawable.*` / `game.app.generated.resources`.
- **`@Immutable`** — was stripped from core types (`GameUiState`, `Piece` classes, `MoveRecord`). It's a Compose stability hint with no runtime effect; `:app`'s Compose compiler re-infers stability (all are immutable-by-construction). Do not re-add `androidx.compose.runtime.Immutable` to core files.
- **Persistence** — `GameViewModel` takes an optional `GameSnapshotSink` (a core interface: `save(GameSnapshot)` / `clear()`), **not** the russhwolf-backed `CurrentGameStore`. `:app` adapts its store via `CurrentGameStore.asSnapshotSink()` (in `persistence/CurrentGameStore.kt`). `GameSnapshot` + `GameSnapshotMapper` live in the core's top-level package so the VM can build snapshots without pulling in platform persistence.

When editing chess logic, ask: *does this need Compose, platform I/O, or russhwolf?* If not, it belongs in `:chess-core`. The `:chess-core` module is the source the RN repo compiles against — re-coupling it breaks that consumer.

### Expect/Actual Boundaries & Platform Glue Fences

> [!CAUTION]
> **DO NOT TOUCH** platform glue and `actual` implementations unless explicitly instructed.
>
> The 3D renderer implementations are finely tuned for each platform's Filament surface path (native C++ desktop, WebGL-backed web, Metal iOS, SceneView Android). Agents will often try to "helpfully" rewrite them to match generic KMP patterns or other platforms' code, which will break the build or rendering pipeline. **Treat these implementations as frozen.**

Key `expect/actual` boundaries and platform glue:
- **`Chess3DBoardRenderer` / `Board3DSupport` (3D Renderers)**: Each target has a dedicated Filament implementation relying on platform-specific C/C++/Swift/JS interop. Desktop uses a native C++ Filament bridge with headless readback; Android uses SceneView; iOS uses Metal through Swift/Obj-C++; Web/Wasm uses WebGL through Filament JS by default, or the `threejs-renderer/` package when Settings → Web 3D renderer picks Three.js. DO NOT attempt to rewrite the platform glue.
- **`StockfishEngine` / `BaseStockfishEngine`**: Each target has a very distinct way of locating, loading, and communicating with Stockfish (vendored binaries on Android, system processes on Desktop, Web Workers on Wasm, ChessKitEngine Swift bridge on iOS). Do not merge or modify these platform-specific bridges.
- **Process and I/O**: Process handling is isolated to `jvmCommonMain` (via `java.lang.Process`). `wasmJsMain` lacks this capability and relies on async JS APIs, while iOS manages it through Swift interop. Do not attempt to move `java.lang.*` usage into `commonMain`.
- **`createSettings(name)` (`persistence/SettingsFactory.kt`)**: russhwolf `Settings` factory; each target constructs its native K/V backend (`SharedPreferencesSettings` on Android, one file per key on desktop, `StorageSettings` on wasm, `NSUserDefaultsSettings` on iOS). **Desktop doesn't use `java.util.prefs`**: it refuses values over 8,192 characters, so the autosave stopped partway through a long game and Save game threw (#276). The files are in `~/Library/Application Support/io.github.ber4444.chess/chess` on a Mac (inside the container in the sandboxed build) and `$XDG_DATA_HOME` or `~/.local/share` on Linux. The first run copies the old preferences over. Constructed once at each entry point and shared by `AppSettings`, `CurrentGameStore`, and `GameHistoryRepository`.
- **`PgnSharer` (`share/PgnSharer.kt`)**: platform PGN export — `ACTION_SEND`+`EXTRA_TEXT` (Android), `FileDialog` save (desktop), `UIActivityViewController` (iOS), `Blob`+`<a download>` (wasm). Injected like `Board3DSupport`; `null` hides the Share button.
- **`VendorRouteExecutor` / `probeAvailableLocalVendors()` / `defaultRulesQaAnswerer` / `defaultNowMs` (`:onDeviceAi`)**: the AI runtime seam. Each target wires a different LLM stack (ML Kit/AICore on Android — Gemini Nano on Pixel 10-class devices, reached by Rules Q&A through `AppRoot`'s `probeAvailableLocalVendors()` and by the Move Coach through its own FULL-only check, `attachGeminiNanoCoach` — Foundation Models via a Swift bridge registry on iOS, `@litert-lm/core` in a module Web Worker on wasm, nothing on desktop or JS). These are not interchangeable and their init/warmup/reset sequences are load-bearing (see the Cactus `reset()` note under AI features). Don't unify them or "promote" one to commonMain. **The two `actual`s have strictly separated jobs and must keep them** — `probeAvailableLocalVendors()` reports *what this device can run* as data, and `VendorRouteExecutor.execute(route)` builds *the one generator it is handed*. Neither reads an `AiRoutePolicy`. All routing lives in `AiRoutePolicyDecider` (commonMain) — see [AI routing](#ai-routing).
- **`nowEpochMillis()` / `todayPgnDate()` (`persistence/Clock.kt`)**: tiny per-platform clock so `commonMain` can timestamp saves without adding `kotlinx-datetime`. JVM actual lives in `jvmCommonMain` (covers Android+desktop); wasm uses `@JsFun`; iOS computes the UTC date from the epoch (avoids the finicky `NSTimeZone` K/N mapping).

## Engine architecture

The chess-AI path is the part that spans the most files:

- `ChessEngine` (commonMain) — minimal interface: `suspend getBestMove(fen)` / `suspend evaluate(fen)` / `suspend configure(difficulty)` (defaulted no-op) / `close()`. `configure` applies a persisted `EngineDifficulty` (Easy/Medium/Hard/Max → Stockfish `Skill Level` 0–20 + a per-move `movetime` budget); the CPU fallback ignores it.
- `UciProtocolClient` (commonMain) — handles async UCI protocol via `UciTransport` (used by Wasm). `configure()` sends `setoption name Skill Level value N` (+ `isready` sync) and stores the `movetime` for subsequent `go movetime`.
- `BaseStockfishEngine` (jvmCommonMain) — blocking UCI process logic wrapped in `withContext(Dispatchers.IO)`; subclasses only implement `resolveExecutablePath()`. Returning `null` means "no binary, use embedded fallback". `configure()` sends the same `setoption` and switches the `movetime`.
- `StockfishEngine` (androidMain) — launches the vendored `libstockfish.so` from the app's `nativeLibraryDir`.
- `DesktopStockfishEngine` (desktopMain) — uses a Stockfish bundled in the packaged app first (`compose.application.resources.dir/stockfish`, staged by `-Pmac.stockfishBinary`; the Mac App Store build needs it because the sandbox only executes binaries inside the bundle), then the system-installed `stockfish` binary or Homebrew installs.
- `WasmStockfishEngine` (wasmJsMain) — uses `stockfish-18-lite-single.js` running in a Web Worker.
- Swift `StockfishChessEngine` (iOS) — wrapping ChessKitEngine, async→sync semaphore bridge, NNUE via `setoption EvalFile`/`EvalFileSmall`, injected through `MainViewController(engine:filamentFactory:)` alongside the Swift Filament view factory.

The engine's move (`engineSide` — Black unless the player switched sides) flows through `pickMoveStockfish` (Move.kt): game state → FEN (`FenConverter`) → engine → UCI move → app move (`UciMoveConverter`) → `SelectedMove` validated against `getAllLegalMoves`. On any failure (null engine, illegal/unconvertible move) it falls back to `pickMoveCPU` (capture-preferring random, defaults to Queen for promotions). **Maia-3 plays the engine side by default (Settings → Opponent) on every platform with a Maia runtime.**
`GameViewModel.setOpponentMoveChooser(OpponentMoveChooser)` is a pure-Kotlin seam in `:chess-core`
(no model there). `moveEngine` asks the chooser first, validates its UCI move like Stockfish's, and
falls back to `pickMoveStockfish` when the chooser declines, throws or is illegal, so a game never
stalls. Only the move choice moves: **the attached `ChessEngine` still serves hints, per-move
assessments and draw offers**. `AppRoot` installs `MaiaOpponent` from `AppSettings.opponent` (**Maia by default** where it runs;
Stockfish only once picked) at `RatingBand.forDifficulty(engineDifficulty)`, so one Easy/Medium/Hard/Max
setting drives both opponents. `MaiaOpponent` samples from Maia's top moves rather than taking the argmax, because the
argmax is a consensus move that plays above the band. `opponentName` names the PGN's Black player.
Engines are injected at platform entry points (`MainActivity`, desktop/wasm `Main.kt`) via `viewModel.attachEngine(...)` after an async `start()`. On Android that start is `AndroidGameViewModel.startEngine`, which runs once per retained holder on `Dispatchers.IO`. It used to run inline in `onCreate`, where it was 344 ms of a 646 ms cold start (the main thread asleep on the UCI handshake), and every rotation started a fresh Stockfish. Because the engine now lands after the first frame, UI that depends on it must observe `GameViewModel.engineAttachedFlow` rather than read the plain `engineAttached` getter once.

Stockfish binaries are vendored at `app/src/androidMain/jniLibs/{arm64-v8a,armeabi-v7a}/libstockfish.so` — official `sf_17` builds, pinned because `sf_18` exceeds GitHub's 100 MB file limit. See `docs/Stockfish.md` for packaging rationale (must be in jniLibs, not assets, because app storage isn't executable on modern Android).

## Persistence & settings

The app persists three things via `multiplatform-settings` (russhwolf) + `kotlinx-serialization`, all constructed over one `createSettings("chess")` backend per entry point:

- **`AppSettings`** (`commonMain/.../persistence/AppSettings.kt`) — typed, observable view over `Settings`. Plain class (mirrors `GameViewModel` — not androidx ViewModel), constructed at the entry point and threaded into `AppRoot` via `LocalAppSettings` (`staticCompositionLocalOf<AppSettings?>`, nullable so `GameScreen` renders in tests without `AppRoot`). Holds `MutableStateFlow`s seeded from settings + write-through setters. Surface: `board3DEnabled` (default true; drives the 3D surface mount/teardown via a `GameScreen` `LaunchedEffect`), `engineDifficulty` (default `MEDIUM`; bridged to `viewModel.setEngineDifficulty` by an `AppRoot` collector), `aiFeaturesEnabled` (default true; the one switch over every AI surface — see [AI features switch](#ai-features-switch)), `aiCoachEnabled` (default true; the Move Coach's own switch under it — `AppRoot` bridges `aiFeaturesEnabled && aiCoachEnabled`, also exposed as `moveCoachActive`, to `viewModel.aiCoachEnabled`, the user-facing half of the Move Coach gate on top of the per-platform build gate), `opponent`, `web3DRenderer` (`Web3DRenderer.FILAMENT` by default, `THREE_JS` the alternative; only the wasm build offers the choice), and `playerSide` (`StateFlow<String>`, read by `SettingsScreen`). The persisted theme override was removed — theme always follows system dark mode.
- **`CurrentGameStore`** (`commonMain/.../persistence/CurrentGameStore.kt`) — autosave/resume-later. The in-progress game is serialized as a `GameSnapshot` (FEN + small `@Serializable` DTOs for `moveHistory`/`positionHistory`/win/draw fields) under a versioned key `current_game.v1`. Saved on every completed move/draw resolution (explicit `autosave()` calls in `deriveNewGameState`/draw handlers — **not** on transient `selectedSquare` updates); restored at construction via `CurrentGameStoreSupport.loadInitialState` (a finished game starts fresh + clears the stale snapshot). `resetGame()` clears it.
- **`GameHistoryRepository`** (`commonMain/.../persistence/GameHistory.kt`) — the list of finished games (`SavedGame` DTOs: id/result/players/moveCount/pgn/moveRecords/playerSide), persisted as one JSON blob under `game_history.v1`, exposed as a `StateFlow<List<SavedGame>>` (newest first, capped at 200). `GameActions` builds the PGN (`PgnSerializer`/`PgnTags`) + `SavedGame` from a `GameUiState` at game end, threading `viewModel.playerSide` so player colors and `SavedGame.playerSide` (`"WHITE"`/`"BLACK"`, default `"WHITE"`) match when playing as Black. `SavedGame.playerSide` is used by `GameHistoryBackfiller` (which only backfills the player's moves) and `HabitAggregator`.

`PgnSharer` (see the expect/actual section above) is injected alongside, mirroring `Board3DSupport`; the Share button hides when `null`. On Android the `AndroidGameViewModel` holder owns `CurrentGameStore` + `GameHistoryRepository` (survives config changes); `PgnSharer` is built in `onCreate` (needs the host `Activity`).

> **Serialize DTOs, never `GameUiState` directly** — `GameUiState` holds `Piece` objects and `Pair`s that are awkward to serialize and easy to desync from rules. The snapshot round-trips board/clocks/castling/ep/turn through FEN (lossless) + small DTOs for the rest. `GameUiState`'s auto-generated `equals` is identity-based on `Piece` instances (they're plain `class`, not `data class`), so round-trip tests compare via FEN + SAN list, not `equals`.

## Navigation

`AppRoot` (`commonMain/.../AppRoot.kt`) is the single navigation host and the single home for `MyApplicationTheme` (always `darkTheme = isSystemInDarkTheme()` — the per-entry-point theme duplication was removed). It owns a `Screen` enum (`GAME`, `HISTORY`, `SETTINGS`, `RULES`, `CHAT`, `LICENSES`) in `rememberSaveable` state and a multiplatform `BackHandler` (`androidx.compose.ui.backhandler.BackHandler`, CMP 1.10) that pops to `GAME` — except from `LICENSES`, which is nested under Settings and pops back there. Entry points render `AppRoot(viewModel, settings, board3D, gameHistory, pgnSharer, moveCoachManager, gameSummaryManager, switchTopPadding, isDebug)` instead of `ChessApp` directly.

**Phones run in landscape.** `MainActivity` is `screenOrientation="userLandscape"` and the iPhone `UISupportedInterfaceOrientations` (`iosApp/project.yml` + `Info.plist`, kept identical) list only the two landscape orientations; iPad keeps all four, and Android 16+ ignores the lock on large screens (targetSdk 36). The game screen's layout follows the **window's shape, not the device**: `usesSideControls(width, height)` (`width > height`) switches `GameScreen` to side rails — Chat/Rules/Settings/History on the left, Reset/Hint/Explain on the right, both as `TransparentUnderlineButton`s — with the coach text along the bottom under the 3D board, or in the right-hand margin beside the 2D board (a strip under a Compose-laid-out square would come out of the board's size). Portrait windows (the desktop build's default 800×900, a narrow browser) keep the original stack. Test tags are identical in both layouts; `LandscapeLayoutUiTest` pins where things land. Desktop `runComposeUiTest` windows default to 1024×768, i.e. landscape.

`AppRoot` is also the wiring point for the AI and coaching surfaces:
- Two `LaunchedEffect` collectors bridge settings → VM: `AppSettings.engineDifficulty` → `viewModel.setEngineDifficulty`, and `AppSettings.aiFeaturesEnabled && aiCoachEnabled` → `viewModel.aiCoachEnabled`.
- It `remember`s the cloud/on-device holders it owns — `OpeningExplainerStateHolder(createOpeningExplainer())`, `ChatViewModel(createPositionChat())`, and `RulesQaStateHolder(...)` over `defaultRulesQaAnswerer(createBundledRuleLookupTool())` — and closes the first two in `DisposableEffect`. It also `remember`s `HabitsManager(gameHistory)` (when `gameHistory != null`, disposed in `DisposableEffect`) and hands it to `GameHistoryScreen`, which renders its habits as the top section of the History list. Unlike the AI managers, `HabitsManager` needs no platform runtime, model, or engine — it is a pure aggregation over `gameHistory`. The move-coach and game-summary managers are *not* created here: entry points own them (they need the platform runtime + lifecycle) and pass them in, then `AppRoot` publishes them via `LocalMoveCoachManager` / `LocalGameSummaryManager` / `LocalOpeningExplainerStateHolder` so `GameScreen` can read them.

### Compose adaptive state and performance patterns

- `AppRoot` wraps each destination in `rememberSaveableStateHolder().SaveableStateProvider(screen.name)`.
  Keep this boundary: it retains drafts and scroll state when switching screens and participates in
  Activity saved-state restoration. Use `rememberSaveable` for user input, review ply/rating band,
  Explain mode, reset confirmation and the finished-game Save guard. Keep renderer readiness,
  transition flags and live runtime objects in plain `remember`; restoring a readiness flag for a
  newly created renderer would skip initialization. This saves UI state, not live AI jobs or transcripts.
  `rememberSaveable(inputs)` does **not** validate old inputs when restoring: Explain saves its armed
  ply and checks it against the current move count, since an engine move can finish offscreen.
- History saves only `selectedGameId`, then resolves the current `SavedGame` from the repository.
  Never put the full PGN/move-record graph in an Android saved-state Bundle. The history grid state
  is hoisted above the list/detail branch so Back returns to the same scroll position.
- History uses `LazyVerticalGrid(GridCells.Adaptive(360.dp))`: compact windows have one column,
  wider windows show cards side by side, and section headers/empty states span `maxLineSpan`.
  Keep one scrolling container for habits and games. Card action buttons use `FlowRow` to wrap
  with narrow windows or enlarged text. Chat remains a chronological `LazyColumn`.
- Every lazy item has a saveable primitive key and a content type. Chat assigns monotonically
  increasing conversation-local message ids in `ChatViewModel` (Retry keeps surviving ids);
  habit identity is category + motif, independent of ranking. Do not key mutable lists by index
  or by message text, since repeated messages are valid. Chat saves its last auto-scroll revision so
  re-entering an unchanged transcript retains the reader's scroll; new content still follows the tail.
- The 2D `Board` uses `Layout` to measure the grid first and animation overlays at one cell's size
  in the **same measure pass**. Animated row/column values are read in placement. Do not reintroduce
  an `onSizeChanged` → `MutableState` → composition size feedback loop or read animation ticks in
  composition. Keep this UI work in `:app`; `:chess-core` remains Compose-free.
- Key remembered dependencies and long-lived effects to their actual owners (for example the
  settings collectors use `LaunchedEffect(settings, viewModel)`). In-memory `StateFlow` UI collectors
  may keep `collectAsState`; lifecycle-aware collection is needed for flows that start external work.
- `AdaptiveStateUiTest` covers saved UI state, offscreen position changes, transcript scroll and
  compact/wide history layout on desktop, and writes form-factor screenshots to
  `app/build/reports/adaptive-ui/` without updating reference images. Its
  saved-registry recreation helper exists because CMP 1.12.2's Skiko `StateRestorationTester` throws
  `NotImplementedError`. `ScreenRestorationTest` separately exercises Android's saved-instance-state
  restoration for Chat/Rules drafts and History selection on a device.

The adaptive skill's Navigation 3/scene migration is a separate architectural recommendation:
this app currently uses the custom host documented above. The existing phone landscape policy and
frozen platform renderer/engine glue remain deliberate repository constraints. Grid/FlexBox API
migrations and new platform posture handling should be reviewed separately, rather than inferred
from the skill's generic examples.

## No monetization (and why the paywall is gone)

There are **no purchases, subscriptions, entitlements or paywall**, on any platform. RevenueCat, the
`monetization/` package, `ProGate`/`ProUpsellCard`/`PaywallScreen`, the `storeMain` source set and
`AppSettings.proUnlocked` were all removed deliberately: the AI surfaces are experimental, and
charging for them was not justified at their quality. Every surface renders wherever the build can
run it.

What survives from the gating work is the **availability** rule, which was never about money: a
surface the build cannot run must not show a control that does nothing. `GameScreen` hides the
Opening Explainer unless `cloudCoachConfigured`; the Rules screen reports itself unavailable when
`defaultRulesQaAnswerer` returns `null` (JS); the Chat screen says it has no coach
server when `cloudCoachConfigured` is false. Keep those signals if you touch these call sites.

The **web build** goes one step further and hides the *paid* AI assistants outright: `wasmJsMain`'s
`Main.kt` passes `AppRoot(aiAssistantsEnabled = false)`, which removes the Chat button (null
`onOpenChat`) and builds no Opening Explainer or Chat holder. Chat and the explainer are billed per
request on the coach server (a Gemini call each; the deployed server has `COACH_LLM_*` set), and the
public web page is the easiest place to run that up. In their place, `belowBoard = { MobileAppLinks() }`
puts the Google Play and App Store links under the board, followed by the privacy policy
(`PRIVACY_POLICY_URL`, the GitHub Pages copy), which covers the web version too.

**Phones and tablets never get the board on the web.** `index.html` runs `mobile-gate.js` before it
fetches anything else and, on a mobile browser, shows only a static HTML page with the two store
links and the privacy policy. `app.js` is loaded with `import('./app.js')` on desktop browsers only,
so a phone never downloads the ~12 MB of wasm. Three details are load-bearing. The landing is plain
HTML because no Kotlin runs there, so its URLs are copies of
`GOOGLE_PLAY_URL`/`APP_STORE_URL`/`PRIVACY_POLICY_URL`, and `WebMobileLandingTest` keeps them in
step. iPadOS Safari reports a Mac user agent, so `maxTouchPoints` is what tells an iPad from a Mac.
And `tools/deploy_web.sh` refuses a dist that loads `app.js` from a `<script>` tag. `MobileGateTest`
drives the real gate script in karma (`karma.config.d/mobile-gate.js`).

What costs nothing stays: the deterministic Move Coach, Explain mode, and **Rules Q&A**. On wasm,
`defaultRulesQaAnswerer` returns `RetrievalOnlyRulesQaAnswerer`: the answer is the bundled rulebook's
best BM25 match, cited, with no model. `onOpenRules` follows whether an answerer exists, not
`aiAssistantsEnabled`. One trap: the wasm `probeAvailableLocalVendors()` reports LiteRT-LM
unconditionally, so `AppRoot` offers **no** vendor in the Rules context when the answerer is
retrieval-only. Otherwise the router takes the on-device route and the reference text is badged
"Written by a model on your device".
`AiAssistantEntryPointsUiTest` pins both configurations.

Also gone with RevenueCat: the iOS test binary's explicit `-L` to the host Swift toolchain, which
existed only to resolve RevenueCat's prebuilt Swift objects. Reintroducing any SDK that ships
prebuilt Swift will likely need it back (see git history for the `linkerOpts` block).

## Licensing

GPL-3.0-or-later. [COPYING.md](COPYING.md) is the Lichess-style statement (copyright, terms,
corresponding-source URL, a per-file exceptions table for third-party code and assets, external
services); [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) holds the attribution detail. Store
builds carry the same information in-app: **Settings → Open-source licences** (`LicensesScreen`,
reached as `Screen.LICENSES`) shows the GPL notice, a link to the repo, the third-party list
(`thirdPartyNotices`), and the full GPL text from `composeResources/files/licenses/GPL-3.0.txt` — a
byte-for-byte copy of the root `LICENSE`, which is also Stockfish's licence text.

Three things to keep straight:

- **The maintainer is the sole copyright holder of the project's own code**, on purpose. Code from
  earlier outside contributors was rewritten (Oct 2026) so that the licence — e.g. a GPLv3 §7
  App Store permission — can be changed without collecting anyone's consent. Accepting outside
  code again reintroduces that problem unless contributions come with an agreement.
- **Stockfish is not covered by any of that.** It is GPL software from its own authors, shipped on
  Android as the official `sf_17` executables, on iOS via ChessKitEngine and inside the Mac app's
  bundle; App Store distribution (iOS and macOS) relies on the same tolerance Lichess's mobile app
  does, plus the in-app licence text and source pointer the Stockfish README asks for.
- **Maia-3 is AGPL-3.0, not GPL.** The bundled model, `MaiaEncoder.kt` and `MaiaGolden.kt` stay
  under the AGPL. They are combined with the GPL app as section 13 of both licences allows, which is
  why the licences screen carries the AGPL text too. The AGPL's network clause is why **Maia must
  not move into `:server`** without offering its source to network users. See COPYING.md's Maia-3
  section and `docs/maia3-model-provenance.md`.
- **Keep `LicensesScreen.thirdPartyNotices`, COPYING.md's exceptions table and
  THIRD_PARTY_NOTICES.md in step.** Adding a vendored asset or engine means adding it to all three;
  the in-app list is what a store user actually sees.

## Cloud retrieval

**The corpus lives in the image, not in Postgres.** `BuildCorpusIndexMain` packages text and
structured opening keys into a version-2 `corpus-index.bin` (3,807 rows, about 1.6 MiB).
`InMemoryPassageRepository` precomputes BM25 statistics once at boot. No model, ONNX Runtime,
remote embedding service, or database is used on the request path.

Retrieval is book-first: longest normalized SAN-prefix match, with up to `BOOK_LIMIT` (two)
book passages ordered by source id. The server's resolved ECO overrides an incorrect caller hint
and reaches both composers. Remaining slots include up to two relevant concept passages when available,
then ECO-scoped BM25 hits, then global BM25 hits. Only positive lexical matches are included;
blank/unknown questions do not invent unrelated passages. Results are unique and capped at four.
ECO stays a structured filter, never query prose. The explainer query is the SAN moves plus the terms
`OpeningThemes` reads off them: without those, only the "Central control" note shares a token with a
move list, and the other three concept notes are unreachable. Book precedence and the leading claim in each
passage must be preserved because composers quote the first passage's first sentence.
**With moves on the board, the fill returns only book lines the game played** (the played moves or
a prefix of them); concepts are unrestricted, and an empty board still admits any line. Without
that rule the ECO-scoped fill ranked the ECO's other lines by SAN-token overlap: 99 of the 100
golden explainer requests carried a continuation or an unrelated sibling (A00 holds dozens of
irregular openings), and the model cited one for a position not on the board. `OnBoardRetrievalTest`
pins it; don't widen the fill back to sibling lines.

`InMemoryRetrievalGroundingTest` checks the eight historical opening probes without Docker.
`LexicalRetrievalTest` checks question-sensitive concept retrieval with and without book hits.
The `book-retrieval` eval now exercises the production repository against 100 golden cases.
`PostgresPassageRepository` remains a historical vector reference: its Docker-backed parity check
compares only the exact book tier, whose ordering is unchanged; related-passage rankings are
intentionally different. `CorpusBookIndex` is still independently checked against that SQL tier.

ONNX, MiniLM and the historical embedding seeder live in the optional `retrievalTools` source set.
`:server:compareRetrieval` compares that former algorithm to production BM25 on fixed probes;
`:server:seed` runs the legacy Postgres seeder. Only these tools need `COACH_EMBEDDING_MODEL` and
`COACH_EMBEDDING_VOCAB`. `:server:verifyModelFreeRuntime` rejects ONNX on the deployed classpath
and is required by CI and `installDist`. Docker downloads no model and copies no vocabulary.
Old vector corpus files fail with an explicit rebuild instruction; rebuild the image on migration.
Both provider clients forward optional `COACH_LLM_REASONING_EFFORT`; leave it unset for provider
defaults, or use `low` when evaluating Gemini 3.8 Flash. Evals record the chosen effort.

**Hosting.** One immutable `RetrievalRuntime` is shared by opening and chat surfaces. The service
remains stateless on `shared-cpu-1x`/512 MB and scales to zero. Keep the existing heap flags and VM
size until a production-shaped BM25 measurement justifies resizing. The previously recorded
304 MB RSS was for the old MiniLM build; the deployed BM25 build measured 167 MiB RSS (equal
high-water mark) during one 100-request run on 2026-11-28, which is a data point, not a sizing study.

### Why the provider LLM "failed" (four causes, none of them the model)

`LlmComposer` fell back on 100% of requests, which read as a quality verdict and was not one. Each
cause is now pinned by a test; all four are worth knowing before touching this path again:

1. **Move numbers counted as sentence boundaries.** `OpeningExplanationValidator` requires 2–3
   sentences, and split on `(?<=[.!?])\s+` — so `2. Ke2` and `1...c5` each read as a sentence end
   and a compliant three-sentence answer was rejected as five or seven. On a chess corpus this
   rejected *every* well-formed answer. `splitSentences` now masks a period preceded by a digit;
   `SentenceCountingTest` replays the verbatim live outputs that were wrongly rejected.
2. **`ChatMessage.content` was non-null.** A reasoning model that spends its budget deliberating
   returns `{"role":"assistant"}` with no `content` key — `MissingFieldException`, swallowed by
   `runCatching{}.getOrNull()` and reported as an ordinary fallback.
3. **`MAX_OUTPUT_TOKENS` was 90**, derived from the 300-*character* output cap — the wrong quantity.
   `LlmChatComposer` had already learned this (2048, with a comment) and the opening route never got
   the fix. Both now share `DEFAULT_MAX_OUTPUT_TOKENS`, pinned equal by a test.
4. **Nothing distinguished the causes.** `ComposeAttempt` now reports budget-rejected /
   provider-error / provider-empty / validator-rejected / accepted, `rejectionReason` names the
   failing rule, and both are logged in production (`opening-provider-failed`,
   `opening-validation-rejected`) and summarized into the `local-llm-compose` scorecard row.

**A bare fallback *rate* is not a finding.** It conflates "never called", "called and errored", and
"wrote something the validator refused" — and here the true cause was in the validator all along.

## Citation sanitization

`ui/CitationSanitizer` strips internal retrieval ids (`[lichess-…]` from `:server`'s corpus,
`[board-goal]`-style ids from the bundled rules corpus) at **every `:app` display path**: Move
Coach, Game Summary, Opening Explainer, and Position Chat — the last both streamed and final.

Three things to know before editing it:

- **`[move-N]` is preserved on purpose.** Those are RAG-2's evaluative-summary citations, and B16
  turns them into tappable board jumps. Widening the regex to eat them deletes the affordance.
- **Streaming needs `sanitizeStreaming`, not `sanitize`.** It additionally drops a trailing
  unterminated `[…`, because mid-stream the closing bracket hasn't arrived and the tag would
  otherwise render character-by-character before vanishing on `done`.
- **Game Summary is the highest-risk consumer** — it runs with no response validator at all, so the
  sanitizer is the only thing between raw model output and the user.

## State and UI

`GameViewModel` (commonMain) is a plain class, **not** an androidx ViewModel — it owns its own `CoroutineScope` and exposes `StateFlow`s (`gameState`, `animState`, `viewState`, `hintText`); callers must call `close()`. Game rules are top-level functions in `Move.kt` and `Piece.kt`. Board state in `GameUiState` is parallel lists (`piecesWhite`/`positionsWhite`, etc.) indexed together, along with a `castlingRights` field tracking availability for both colors. Turn alternation is driven by animation completion: `animationEnd()` triggers the engine's move after the player's animation finishes, and starts `runIdleAnalysis` when control returns to the player.

**Recent Features:**
- **Castling:** King moves of 2 squares automatically update the corresponding rook's position and castling rights. `PieceAnimationState` supports a `secondaryPiece` to animate the Rook alongside the King.
- **Pawn Promotion:** Reaching the back rank transitions `gameState` to a `pendingPromotion` state (which displays a `PromotionDialog` UI). Normal moves are blocked until the user selects a piece (or the CPU picks one), which then replaces the Pawn and completes the turn. `SelectedMove` encapsulates both the move coordinates and the optional `PromotionType`.
- **En Passant:** Captured pawns are removed from their original square (not the destination) in `deriveNewGameState`. The `enPassantTarget` state field tracks double pushes, and `FenConverter` correctly emits/parses the en passant FEN field.
- **Draw detection:** Threefold repetition (`positionHistory` of FEN position keys, cleared on irreversible moves), fifty-move rule (real `halfmoveClock`/`fullmoveNumber`, now emitted/parsed by `FenConverter` and sent to Stockfish), and insufficient material — all evaluated in `deriveNewGameState` via `applyDrawConditions` (`DrawConditions.kt`), setting `WinState.DRAW`.
- **Draw agreements:** The engine proactively offers draws in drawish positions (`tryEngineDrawOffer`, judged by positional evaluation in `UciEvaluation.kt` or a material fallback); `DrawOfferDialog` lets the player accept or decline. Supported via the `drawOffer` fields in `GameUiState`. **There is no player-initiated draw offer in the UI** — the *Offer Draw* button was removed. `GameViewModel.requestDrawOffer`/`offerDraw`/`canOfferDraw` are deliberately kept: `:chess-core` is published to the React Native consumer, so removing them is a source break, and the accept/decline half of the flow shares the same state fields.
- **Per-move assessment:** every ply carries a `MoveAssessment` (`cpBefore`/`cpPlayed`/`cpBest`, `cpLoss`, a `MoveClass` from BEST/EXCELLENT/GOOD/INACCURACY/MISTAKE/BLUNDER, and `motifs`) on its `MoveRecord`, computed by `MoveAssessor` + `MotifDetector` in `:chess-core`. `animationEnd()` starts `runIdleAnalysis` on a cancellable `analysisJob` once the engine's reply has animated and control is back with the player. It finds the most recent unassessed **player** move, searches the positions before and after it, detects motifs, rewrites the record, autosaves, and then fires `onMoveCoached`. **Both searches run at full strength for a fixed 500 ms (`ANALYSIS_THINK_TIME_MS`), not at the opponent's setting** (#223): at Easy's Skill Level, 9 of 53 "X was stronger" lines on the golden set named a move that wasn't, against 2 of 72 this way. `withEngineStrength` raises the engine and puts the setting back, and the opponent's own search takes the same lock, so moving mid-analysis never buys a full-strength reply. The score of the position *after* the player's move (`MoveRecord.cpAfter`) that Stockfish's reply search yields ran at the opponent's strength, so it is only a fallback, and it is null when an `OpponentMoveChooser` (Maia, the default) replied. Don't filter targets on `cpAfter != null` again: that silently left every move unassessed under Maia, so no coach line and no move-quality colour. **Every score is White-perspective, so `MoveAssessor.assessMove` takes the `mover`**: a Black move that costs Black *raises* the score, and the old side-blind `cpBest - cpPlayed` graded nearly every Black move BEST (green). The side-blind signature survives only as a `@Deprecated` overload for the published API. Records saved before the fix are re-graded exactly from their stored scores by `MoveAssessor.regrade` (mover read off `fenAfter`) wherever they are read back: `GameSnapshotMapper.toState` and `GameHistoryRepository.load`. This is what grounds the coach and the summary — **code detects, the model only narrates**; `DeterministicCoach` turns the record into the headline/explanation floor. Two consequences: the `MoveClass` thresholds (10/30/60/100/300 cp) are calibrated to *Stockfish's* scale, so swapping engines invalidates stored assessments, and no engine means no assessments at all. `GameHistoryBackfiller` (constructed at every entry point once an engine attaches) fills them in for games saved before the feature existed, respecting `SavedGame.playerSide` to backfill only the player's moves (rather than assuming White is human), and grading them at the live analysis's strength and budget. It shares the one engine process with the opponent, so it never calls the engine directly: each search goes through `GameViewModel.tryBackgroundSearch`, which holds `engineStrengthMutex`, refuses rather than queues when the game needs the engine, and restores the setting. **One search per call**: a single 500 ms search fits inside the player's 500 ms move animation, so the opponent's reply isn't delayed. `engine.evaluate(record.fenAfter)` is already White-perspective (`UciEvaluation.toWhitePerspective`), so don't negate it.
- **Hint:** `GameViewModel.requestHint()` / `hintText` / `clearHint()` — asks the attached engine for the best move and formats it as SAN ("Hint: Try Nf3"). No LLM, no network. The button is hidden with no engine attached (the CPU fallback's capture-preferring random move would be confidently wrong), and the query always runs at `EngineDifficulty.HARD`. **Two fences:** the difficulty restore runs in `withContext(NonCancellable)` — `requestHint()` cancels the previous `hintJob`, and `ChessEngine.configure` is suspending, so a plain `finally` threw at its first suspension point and left the opponent at Skill Level 20 for the rest of the game; and `engineStrengthMutex` serializes hint vs. `runIdleAnalysis`, since Skill Level is process-wide UCI state that `BaseStockfishEngine`'s per-exchange mutex does not cover.
- **Cross-game habit aggregation (B6 / RAG-5):** `HabitAggregator` surfaces both tactical habits (recurring costly motifs like `hangs-piece`, or general lost winning chances fallback) and behavioral habits (excessive hint-taking: $\ge 2$ hints in a game, across $\ge 2$ games in the window) alongside each other as part of a unified "player profile" at the top of the **History** screen (`habits/HabitsSection.kt`, emitted into `GameHistoryScreen`'s list — there is no separate Habits screen or button), styled with category badges (`TACTICAL HABIT` / `BEHAVIORAL HABIT`). Hint usage is recorded per-move on `MoveRecord.hintUsed` in `:chess-core`. Reprojects existing `MoveAssessment` and hint data into practice positions (`fenBefore` + `bestMoveSan` or the played hint move) and uses `HabitNarrator` for deterministic headlines and explanations (no LLM, no network). Owned by `HabitsManager` (which observes `GameHistoryRepository.games` and requires no platform runtime or model). The section appears only once at least one game is saved; with games but no habit yet it shows a one-line empty state. `habitsSection` is a `LazyListScope` extension emitted into the History `LazyColumn` and must not wrap itself in another vertical scroll — same-direction nested scrolling throws at measure time, which is how the original standalone Habits screen crashed whenever it had a habit to show. `HabitsUiScenarios` (Android device + iOS simulator) pins the rendering.
- **Game lifecycle & persistence (issue #39):**
  - **Move history + SAN + PGN** — `deriveNewGameState` appends a `MoveRecord` (UCI + SAN + `fenAfter`) per ply; `SanConverter` builds SAN (with disambiguation/castling/promotion/`+`/`#`); `PgnSerializer` emits the Seven Tag Roster + movetext.
  - **Autosave + resume-later** — the in-progress game is serialized as a `GameSnapshot` (FEN + DTOs) on every move and restored on next launch (`CurrentGameStore`/`CurrentGameStoreSupport`); a finished game clears the snapshot so the app starts fresh.
  - **Game history + save/share** — at game end the popup offers **Save game** (writes a `SavedGame` to `GameHistoryRepository`, double-save guarded) and **Share PGN** (platform `PgnSharer`); the **History** screen lists saved games with a detail view + delete. `SavedGame` records `playerSide` (`"WHITE"`/`"BLACK"`), passed from `viewModel.playerSide` via `GameActions.toSavedGame` and `GameActions.pgnTags`/`toPgn` so player colors and saved games match when playing as Black.
  - **Engine difficulty** — a persisted `EngineDifficulty` (Easy/Medium/Hard/Max) weakens/strengthens Stockfish via `setoption name Skill Level` + a per-move `movetime` budget, applied through the additive `ChessEngine.configure`. Selected in **Settings**.
  - **Settings & navigation** — `AppRoot` hosts a `Screen` enum (GAME/HISTORY/SETTINGS/RULES/CHAT/LICENSES) + multiplatform `BackHandler`; `SettingsScreen` holds five persisted controls (plus, where `maiaAvailable`, an Opponent choice — Maia by default — whose difficulty rows then show the rating band each level plays like): the engine-difficulty selector, the 3D toggle (default on), the *Use AI features* switch (default on) with the AI Move Coach toggle (default on) under it, disabled while AI features are off, and the player-side selector (`AppSettings.playerSide` — picking Black makes the engine open). The wasm build adds a *Web 3D renderer* choice (Filament or Three.js; `webRendererChoice`). The persisted theme override was removed (theme follows system dark mode).
- **3D Board View:** The 3D toggle lives in **Settings** (`AppSettings.board3DEnabled`, default on); `GameScreen` observes it and re-runs its entry/teardown frame choreography when it flips. Exactly one board (2D `chess_board` or 3D `board_3d`) is visible at a time. The 3D view is defined by the `Chess3DBoardRenderer` interface in `commonMain`, injected mirroring `ChessEngine`. `Board3DSceneMapper.fromFen` turns a FEN into a renderer-agnostic `Board3DScene`. Interaction (camera drag, pinch zoom, ray-picked tap-to-move, and piece transitions) uses shared commonMain logic (`OrbitCameraController`, `CameraMath.rayFromScreen`, `BoardRayPicker`, `Board3DSceneDiffer`) so backend cameras stay in sync with the picker.
  - **Desktop backend:** **Native C++ Filament**. `DesktopFilamentChessRenderer` delegates shared FEN-to-scene, camera, selection, and transition logic to `FilamentEncodedChessRenderer`, then drives a JNI/CMake bridge (`desktop_filament_bridge`) that renders `chess.glb` with the same fixed Filament instance-pool convention as iOS/web. The native bridge uses a headless Filament swap chain, papermill IBL/blurred skybox KTX assets from common Compose resources, and `Renderer::readPixels` to hand RGBA frames to `ImageBitmapChess3DSurface`. Run `tools/fetch_filament_desktop.sh` after a clean checkout to fetch the gitignored Filament desktop release used by the bridge.
  - **Web backend:** **Filament (Wasm)**. `FilamentWasmChessRenderer` delegates lifecycle, camera, scene, selection, and animation state to `FilamentEncodedChessRenderer`, then its Wasm peer dynamically loads `filament.js` from `unpkg` and renders through WebGL into an absolutely positioned overlay `<canvas>`. The peer queues encoded scene/camera state until the JS renderer is ready. Filament is the default because it loads the same `chess.glb` as Android; **Settings → Web 3D renderer** (`AppSettings.web3DRenderer`) switches to `ThreeJsChessRenderer`, which draws the `threejs-renderer/` package (served from `threejs-renderer/src` as wasm resources) into Compose's own WebGL target instead of an overlay canvas. `wasmBoard3DSupport` picks the renderer when the board mounts, and `docs/architecture.md` has the heap and first-frame comparison between the two.
    - **The idle board does not draw here either.** The glue's `render()` used to call `requestAnimationFrame` unconditionally, so an untouched board redrew at the display refresh rate for as long as the page was open. It now schedules a frame only while `chess3dFrameLoopGate.shouldRender` holds, fed from Kotlin by the same `FilamentChessPeer.setRenderingActive` the iOS backend uses — **"a frame was published recently"**, never "an animation is running", for the reason the Android note gives. Measured on an M4 with the board idle and the same forced-paint sequence in both arms: **0 draws with the gate against 16 with it pinned open.**
      - **The gate's second term is what makes the board appear at all, and it is a count, not iOS's boolean.** Async init (`Filament.init`, then `loadResources`) routinely outlives the driver's ~48 ms dirty window — the Kotlin peer polls readiness every 100 ms — so the queued scene reaches the glue with `wantsRender` already false; parking on that alone renders nothing, ever. iOS clears the equivalent flag when `beginFrame` reports a frame landed, and **that is not available on the web**: `filament.js` exposes `render(swapChain, view)` as `void`, and substituting the `beginFrame`/`renderView`/`endFrame` triple would drop the `Engine::execute()` that the binding's `render()` also performs and that is not exported at all (`jsbindings.cpp`). So the loop owes `DRAW_SETTLE_FRAMES` attempts after each push instead of one confirmed frame.
      - **`!assetReady` is not a texture-upload fence here.** Android's is, because SceneView finalizes uploads inside its frame loop; `filament.js` decodes on its own `setInterval`, so parking mid-load is safe. The term earns its place only by keeping the loop alive across init so the first frame after the asset lands needs no further push.
      - `dispose()` now stops the loop and `loopActive` keeps it stopped until the next `init()`. The old `render()` rescheduled unconditionally, so **every 2D↔3D toggle left another live rAF loop drawing against a destroyed Engine** for the life of the page.
      - `FrameLoopGateTest` (wasmJsTest) injects the real glue into the karma browser and pins the decision plus its wiring. It never calls `init()`: software WebGL cannot bring Filament up (`Engine.create` crashes), which is exactly why the decision is a separate pure `chess3dFrameLoopGate`. A frame actually landing needs a real GPU — verify with `./gradlew :app:wasmJsBrowserDevelopmentRun`.
    - **`render()` calls `gl.flush()` after every frame, for Safari.** Filament's frame skipper polls its fence with `clientWaitSync(sync, 0, 0)` (no `SYNC_FLUSH_COMMANDS_BIT`), relying on the browser to flush at the end of the task. Chromium does; Safari 27.2 never submits the fence, so it never signals, every `beginFrame()` after the first two is declined, and the board never draws (measured: 388 frames, 0 draw calls, every poll `TIMEOUT_EXPIRED`). Anything that forces a submit, such as a `readPixels` in a debugging probe, "fixes" it, which makes this easy to misdiagnose. `FrameLoopGateTest` pins the render-then-flush order.
  - **iOS backend:** **Metal-native Filament**. `FilamentIosChessRenderer` delegates the same shared encoded renderer lifecycle to `FilamentEncodedChessRenderer`, then hosts a Swift `FilamentChessView` (`CAMetalLayer` + `CADisplayLink`) through `UIKitView(interactive = false)` so Compose `pointerInput` intercepts touches and the shared `OrbitCameraController` / `BoardRayPicker` pipeline drives the camera. Swift/Obj-C++ owns the Filament C++ renderer (`FilamentChessRenderer.mm`), while Kotlin owns FEN-to-scene mapping, move arcs, selection bounce, and camera state. The normal `iosApp` Debug/Release configs link Filament through `iosApp/iosApp/Filament/filament.xcconfig`; run `tools/fetch_filament_ios.sh` after a clean checkout to fetch Filament v1.81.0 xcframeworks and stage the KTX IBL assets. The previous iOS three.js/WKWebView path was removed after issue #54; see `docs/plans/ios-filament-spike-result.md`.
    - **The idle board does not draw here either.** `FilamentChessView` parks its `CADisplayLink` (`isPaused`) once the board is settled; without it an untouched board re-rendered at up to 120 Hz for as long as it was on screen — measured on an iPhone 17 simulator at **1.96 s of process CPU per 10 s idle window, against 0.02 s with the gate**. `CADisableMinimumFrameDurationOnPhone` in `Info.plist` and the 30–120 Hz `preferredFrameRateRange` stay: they are right for the animating case, and what was wrong was running the loop at all with nothing to draw.
      - The signal comes from Kotlin, not from the view: `Board3DAnimationDriver`'s dirty flag → `FilamentChessPeer.setRenderingActive` → `FilamentChessNativeView.setRenderingActive`. It is **"a frame was published recently"**, never "an animation is running", for the reason the Android note gives — and `FilamentEncodedChessRenderer` additionally calls `driver.markDirty()` on `SetCamera`/`Resize`, since a camera drag publishes no scene and a loop parked on the scene signal alone would sit out the whole drag.
      - `FrameLoopGate` (in `FilamentChessView.swift`, pinned by `FrameLoopGateTests`) ORs that signal with two backstops, and both are load-bearing. The view is created before it has a size, so the renderer — and the display link — is built later from `layoutSubviews`, by which time the driver's dirty window may already have closed on a scene queued in `pendingScene`; starting the link parked there never draws the board at all. And `Renderer::beginFrame` declines frames, so `-render` returns `BOOL` and only a frame that actually landed clears the "undrawn state" flag. (The web backend needs the first backstop for the same reason and cannot have the second — see its note above.)
      - The asset-load fence is satisfied by construction rather than by polling: `-loadGlb` uses gltfio's **synchronous** `ResourceLoader::loadResources` ("blocks until all textures have been decoded") and `-initWithMetalLayer:` returns nil if it fails, so a renderer that exists can draw a fully textured board. `-isAssetReady` is still a real query in the gate because switching to `asyncBeginLoad` would make it briefly false — and would then also need `asyncUpdateLoad()` driven from `-render`, which is exactly the shape Android needs because SceneView finalizes those uploads inside its own frame loop.
  - **Android backend:** A Filament renderer via **SceneView** (`io.github.sceneview:sceneview`), the Jetpack-Compose-native Filament wrapper (`AndroidSceneViewChessRenderer`). The renderer is a Compose-observable state holder behind `Chess3DBoardRenderer`; `AndroidBoard3DSurface` hosts SceneView with `SurfaceType.Surface`, papermill IBL/skybox KTX assets, and a transparent Compose overlay that receives the shared gestures because SceneView consumes touches. SceneView's model loader loads the `chess.glb` asset and fixed `ModelNode` pools render the board, pieces, and selected-square highlight. This replaced the original hand-written Filament `Engine`/`Renderer`/`SwapChain` + `SurfaceHolder.Callback` plumbing; Materia and a raw NDK Vulkan renderer were evaluated and rejected (see `docs/plans/issue-32-3d-ui-m3-android.md` and `docs/plans/issue-32-3d-ui-unresolved-questions.md`).
    - **The idle board does not draw.** SceneView's `FrameRatePolicy.OnDemand` (the default since sceneview 4.38, passed explicitly in `AndroidBoard3D`) draws while something changes, then parks. Without it an untouched 3D board redraws at the panel refresh rate forever: 120 fps on a Galaxy Z Fold3, 60 fps and ~1.76 cores on a Pixel 7a, GPU rail 10.36 J per 10 s idle window. It replaced the hand-kept `isRendering` binding (4.29–4.37; see git history for the dirty signal it needed), and the library now tracks node moves, camera-node writes, resizes and async texture uploads itself. Two fences remain. **Writes the library cannot see must call `renderInvalidator.requestRender()`**: the pooled nodes' renderable visibility and material swaps (a piece changing mesh or colour in place, a highlight changing tone) move nothing. And **every `CameraNode` write requests a frame** (`onComponentChanged`), so the per-frame camera re-apply below goes through `CameraApplier`, which writes only when the params or the shown FOV differ. Unconditional, it re-armed the loop from inside each frame: measured at 50–60 fps idle on 4.65 before the guard, and 0 frames over 15 s idle after it.
    - **Piece transforms bypass composition.** `AndroidBoard3DSurface` composes from `BoardLook` (which piece each slot shows, plus the highlights); `PieceTransforms` writes position and rotation to the pooled nodes from the driver's callback. Reading the interpolated `Board3DScene` in composition recomposed all 32 slots on every animation frame: on a Pixel 7a (2026-12-22, 3 runs each) ~300 surface recompositions per 5 s of selection bounce against 0 now, and a median main-thread frame of 6.3 ms against 4.3 ms. Both ran at 60 fps, so this saves CPU, not dropped frames. A scene that reassigns slots (a capture, a promotion, a new game) is held back until composition has swapped the meshes, or one frame shows the old pieces on the new squares.
    - **The camera is re-applied in SceneView's `onFrame`, not only in a `SideEffect`.** `CameraNode.setView()` calls `updateProjection()`, which rebuilds SceneView's **28 mm default lens (vertical FOV 46.4°)** over ours. Since 4.38 that happens once per (view, camera) in a keyed `LaunchedEffect` and again on every resize, rather than on every recomposition of SceneView's body as in 4.30 (where it zoomed a portrait board in on every wake of a parked board, e.g. after Hint). Either way it can land after our `SideEffect`, so `onFrame`, which runs immediately before `beginFrame`, re-applies the camera; `CameraApplier` compares the camera's actual vertical FOV, so a lens reset with unchanged params is still caught. Keep the `onFrame` lambda `remember`ed. Not covered by CI: the one device test that brings up a real Filament surface is `@Ignore`d because it takes the swiftshader emulator offline.

## AI features

**Five** AI surfaces exist. Before changing any of them, know which one you're in — they share the
`:onDeviceAi` seam but differ in privacy class, runtime, and gating:

| Surface | UI entry | Policy | Orchestrator (`:onDeviceAi`) | `:app` holder |
|---|---|---|---|---|
| Move Coach | panel under the board, on **your** last move once it is assessed | `moveCoachOffline` (LOCAL_ONLY, 0¢) | `DefaultAiCoachOrchestrator` | `movecoach/MoveCoachManager` |
| Game Summary | **none** — removed from the game-over popup in #168 (2026-11-06); the orchestrator stays for the RN consumer and the benches | reuses `moveCoachOffline` | `DefaultGameSummaryOrchestrator` | none (`GameSummaryManager` deleted in #168) |
| Rules Q&A | **Rules** screen | `rulesQaOffline` (LOCAL_ONLY, 0¢) | `DefaultRulesQaOrchestrator` + `BundledRuleLookupTool` | `rules/RulesQaStateHolder` |
| Opening Explainer | post-game panel | `openingExplainer` (PUBLIC_OR_SYNTHETIC, 0.2¢) | `DefaultOpeningExplainer` | `opening/OpeningExplainerStateHolder` |
| Position Chat | **Chat** screen | `positionChat` (PUBLIC_OR_SYNTHETIC, 0.2¢) | `DefaultPositionChat` | `chat/ChatViewModel` |

Shared plumbing: `AiRoutePolicies` + `AiRoutePolicyDecider` (see [AI routing](#ai-routing)),
`OnDeviceTextGenerator`/`VendorRouteExecutor` (the `expect` seam every local runtime implements),
`MoveCoachPromptBuilder`/`MoveCoachResponseValidator` (300-char bound, forbidden phrases, grounding),
`MoveCoachFallback` (deterministic text). `:coachApi` holds the cloud wire models; `:server` holds
the two cloud routes; `:evals` gates grounding regressions in CI (routing and fluency are scored but do **not** yet fail the build).

> **No validation retry.** The retry loop and `MoveCoachPromptBuilder.buildRetry` were completely removed; a
> validation failure emits `MoveCoachFallback` immediately. `DefaultAiCoachOrchestratorTest` pins
> `generateCount == 1`.
>
> **Structured output: there isn't any, on any surface.** KSP schema generation (`genai-schema-compiler`) was dropped deliberately, and the `Generable`/`Guide` expect/actual annotations that replaced it in `:onDeviceAi` have **zero annotation sites** — nothing in the repo is annotated with either. The move coach asks for prose and gets prose: `MoveCoachPromptBuilder` requests no schema, and `DefaultAiCoachOrchestrator.runGeneration` is `stripCodeFence(rawText).trim()` handed straight to `MoveCoachResponseValidator`. No JSON is decoded anywhere on that path — the `kotlinx.serialization.json.Json` and `decodeFromString` imports in that file are dead, and `stripCodeFence`'s own KDoc records the history ("named for JSON originally, and kept when the prompt stopped asking for JSON at all").
>
> One consequence is live and easy to miss: because the raw text goes to the validator unparsed, a model that *did* emit `{"headline": …, "explanation": …}` would have the whole blob accepted and rendered verbatim in the panel. `DefaultAiCoachOrchestratorTest`'s "success path" case currently pins exactly that — it feeds a JSON payload, asserts `Success`, and never asserts the resulting text.

### AI features switch

Settings → *Use AI features* (`AppSettings.aiFeaturesEnabled`, default on) is the user's one off
switch for the surfaces above, and the privacy policy and both store listings promise what it does.
`AppRoot` applies it entirely in `:app`; nothing in `:onDeviceAi` knows about it (an
`AiUserSetting.DISABLED` would be a source break for the RN consumer's exhaustive `when`s). Off means:

- **Move Coach** — `LocalMoveCoachManager` is published as `null`, so `GameScreen` renders no panel
  and no Explain button, *and* the VM gate is `aiFeaturesEnabled && aiCoachEnabled`, so no coach
  request runs at all. Hiding the panel alone would not be off. The coach's own switch keeps its
  stored value and is shown disabled; `hideWindow()` clears the last line when the switch goes off.
- **Opening Explainer and Position Chat** — `LocalOpeningExplainerStateHolder` is `null` (GameScreen's
  `LaunchedEffect` is keyed on it, so a request in flight is cancelled too) and `onOpenChat` is null.
  The Chat route also guards itself, for a screen restored from saved state.
- **Rules Q&A** — stays, without a model. The context provider offers **no vendor** and skips
  `probeAvailableLocalVendors()` entirely, so the decider falls back and `groundedOrFallback` answers
  from the rulebook with a citation (the web build's path). Skipping the probe is the point: on
  Android it is what calls ML Kit (diagnostics to Google, and an AICore model download on some
  devices). Rules stays on screen only where an answerer exists (`defaultRulesQaAnswerer` non-null).
- **Not covered, on purpose:** the opponent (Maia-3 or Stockfish), Hint, per-move assessments, and
  History (habits and the Maia explorer). They are the game and its analysis, and all run on-device.
  Nor is the web build's dev-only model download behind `?coach=1`, which runs at startup whatever
  the setting says.

`SettingsScreen`'s note under the switch comes from `aiFeaturesNote(cloudFeatures, rulesModel)`, so it
names only what the build has. `AiFeaturesSwitchUiTest` (desktop) pins the AppRoot wiring and the
disabled coach row; `AiFeaturesNoteTest` pins the note. **A new AI surface must honour the switch**,
and the policy (`docs/store/privacy-policy.html`) and listings must say so.

### Human-move explorer (History → game detail)

"What players at this level play here?", one position at a time, in `explorer/` (`:app`): Maia-3's
prediction for a rating band, through `HumanMoveExplorer` (cached per history and band). It is not
one of the five text surfaces and does not go through `AiRoutePolicyDecider`, because its output is
data (moves and shares), not prose. It lives in History only: what humans play is assistance while a
game is still going. The same predictor plays the Maia opponent (see *Engine architecture*).

- **Maia has its own seam (`HumanMovePredictor` / `MaiaRuntime`), not `OnDeviceTextGenerator`.**
  `MaiaEncoder` is a port of `maia3/dataset.py`. Every history position is mirrored and
  colour-swapped when Black is to move, and a wrong mirror still returns a plausible distribution,
  so `MaiaEncoderTest` pins it against Python-generated `MaiaGolden`.
  - **Platforms.**
    - Android and iOS run the **bundled LiteRT** `maia3-5m-int8.tflite`; web runs the same file,
      downloaded from Hugging Face (below):
      - Android: LiteRT `CompiledModel` on the CPU, owned by a dedicated `Maia-LiteRT` thread.
      - iOS: the TFLite C API through cinterop. `:app:fetchLiteRtIos` downloads TensorFlowLiteC
        2.17.0, SHA-256-checks it and caches it in the Gradle home; `iosApp/project.yml` links it next
        to the static `ChessApp` framework.
      - Web: LiteRT.js from jsDelivr, on its WASM CPU backend.
    - Desktop runs the ONNX export through ONNX Runtime, because LiteRT publishes no desktop JVM
      runtime.
    - `MaiaModelFiles` pins every file.
  - **The bundled file is int8 on purpose.** The float export was 18.9 MB of the 21.7 MB Play download
    increase Maia caused; weight-only int8 (`tools/maia3/quantize_litert.py`) is 5.0 MB compressed,
    still computes in float32, and keeps the same top move in 99.5% of self-play positions (mean TV
    distance 0.0047). The parity tests therefore compare by **share, not rank**: same top move, each
    PyTorch top-5 share within `BundledMaiaParity.INT8_SHARE_TOLERANCE` (0.02), because the int8 file
    swaps one near-tied fifth move in `MaiaGolden`. That tolerance is duplicated in
    `quantize_litert.py` and `MaiaOnDeviceTest` (which cannot see commonTest); change all three
    together. Dynamic-range int8 and int4 were measured and rejected (see the provenance doc).
  - **The int8 file keeps its weights inside the flatbuffer, and iOS depends on it.** litert-quantizer
    writes weights after the flatbuffer and points at them by offset; TensorFlowLiteC 2.17's
    `TfLiteInterpreterCreate` drops the model's allocation, so those load as empty tensors and every
    inference fails with "Input tensor N lacks data" (in `MaiaLiteRtSimulatorTest` it surfaces only
    as `IllegalStateException`; the TFLite error is in the test XML's `system-out`). Android's
    newer LiteRT reads either layout, so only the iOS test notices. `quantize_litert.py`'s
    `inline_buffers` rewrites the output; don't drop it, and don't swap in a quantizer output that
    skipped it.
  - **The runtime seam is `suspend`** (`MaiaRuntime.moveLogits`, `maiaRuntimeFactory`), because
    LiteRT.js is asynchronous.
  - **Web downloads the model; it does not bundle it.** The app's Fly.io host would otherwise pay
    egress on 5.9 MB per visitor. `MaiaRuntime.wasm.kt` fetches
    `https://huggingface.co/ber4444/maia3-5m-litert/resolve/<MODEL_REVISION>/maia3-5m-int8.tflite`, pinned to a commit so the URL is immutable. It
    hashes the bytes against `MaiaModelFiles.WEB_TFLITE_SHA256` before LiteRT.js compiles them. A new
    model means a new upload and a new `MODEL_REVISION`. `WEB_TFLITE_*` equal `TFLITE_*` today but
    are kept separate on purpose: they describe the upload, which moves only when a re-quantized file is
    uploaded. **Uploads are add-only**: the float `maia3-5m.tflite` stays in the repo because web
    builds before the int8 upload pin the commit that added it (`d80145dd`).
  - **The LiteRT.js `import()` needs `/* webpackIgnore: true */`**, or webpack turns it into a failing
    bundled-module lookup.
  - **Loading is lazy on purpose.** The factory only checks that the resource exists, and the model
    is read on the first prediction. On a Pixel 10 Pro XL that takes ~170 ms, then ~30 ms per position.
    Creating the runtime in composition would put that load in cold start.
  - **Model changes.** Changing the model means re-exporting and re-quantizing with `tools/maia3`, then
    updating every bundled copy, the Hugging Face upload and `MODEL_REVISION`, `MaiaModelFiles`,
    `docs/maia3-model-provenance.md` and `MaiaGolden.kt` together. The platform tests fail on a hash
    drift.
  - **R8.** The LiteRT AAR ships its own consumer rules.
  - **No foreground service, on purpose.** LiteRT 2.4.1 pulls in Play AI Delivery (for
    `AiPackModelProvider`, which downloads models as Play AI packs), and with it Play Asset Delivery
    and WorkManager: a `dataSync` foreground service plus `FOREGROUND_SERVICE`,
    `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK` and `RECEIVE_BOOT_COMPLETED`. Play then wants a
    foreground-service declaration the app has no use case for. `app/build.gradle.kts` excludes
    `com.google.android.play:ai-delivery`. `litert-api` declares the two `FOREGROUND_SERVICE`
    permissions itself, so `androidApp`'s manifest removes them with `tools:node="remove"`.
    `verify<Variant>MergedManifest` fails `assemble`/`bundle`/`check` if any of them comes back.
- **Availability.** The panel renders only when `HumanMoveExplorer.canAnswer()`, meaning a Maia
  runtime exists. A game saved without `moveRecords` shows no panel.

### Fallback states (B17)

`AiRoutePolicyDecider.FallbackReason` is a **sealed** class — the routing/validation/quota/timeout
taxonomy, with `Other(message)` for free-form causes. It reaches the UI *typed*; do not flatten it
to `reason.description` at the manager boundary, which is what previously made every fallback render
identically. `:app`'s `movecoach/FallbackPresentation` is the single place it becomes a product
state, and there are only three:

- **`Silent`** — no-model, offline, no-route, backgrounded, validator veto, and **CRITICAL thermal**.
  The deterministic line is the product, so it renders as ordinary coach text with no error chrome.
  This is the "never render a dead panel on CRITICAL thermal" guarantee; it holds only because the
  orchestrator's fallback text is always non-blank (pinned by `DefaultAiCoachOrchestratorTest`).
- **`Labeled`** — quota only. Waiting changes the outcome, so the user is told.
- **`Retryable`** — timeout only. `MoveCoachManager.retry()` / `GameSummaryManager.retry()` replay
  the last request.

Two things follow. Adding a `FallbackReason` case is a compile error in `FallbackPresentation.of`
until someone decides which state it maps to — that is the point of B17. And a validator's `Invalid`
reason stays a plain `String`: it names *which rule broke* for the log line, and every rejection maps
to the one product state `FallbackReason.Validation`. Don't type it.

Note the bench runners (`AndroidBenchRunner`, `IosBenchRunner`) serialize `reason.description`, whose
strings are unchanged from the old constants — the JSONL that `docs/benchmarks/on-device-ai/` consumes
must stay stable.

### AI routing

`AiRoutePolicyDecider.decide(policy, context)` in commonMain is the **single** routing authority.
Three fences, all load-bearing:

1. **The decision carries its route.** `Decision.RunOnDevice(route: VendorRoute)` — there is no
   second step in which a route can be chosen, so no platform code can disagree with the policy.
   `decide()` is called **once** per request, by the orchestrator; the route it returns is what gets
   handed to `VendorRouteExecutor.execute(route)`. Don't reintroduce a `resolveVendorRoute`, and
   don't let an `actual` read an `AiRoutePolicy`.
2. **Capability is data, not an `expect`.** `AiContextSnapshot.availableLocalVendors` is a
   `List<VendorRoute>` filled by `probeAvailableLocalVendors()` at the entry point,
   most-preferred-first (Android offers ML Kit alone; it is `Unavailable` on emulators and most phones, so
   the list is often empty, and on a Pixel 10 Pro XL it reports FULL). The Android Move Coach builds its
   own one-route list (`MlKitPrompt(FULL)`), because FULL is the model its audit covered. `isDeviceModelAvailable` is a derived getter over it — **do not** add it back as a
   stored field, or the two can drift.
3. **Cloud-capable vendors are filtered by policy.** `VendorRoute.isCloudCapable` plus
   `AiRoutePolicy.permitsCloud()` (the one cloud predicate; `decide()` is its only caller) mean a
   `LOCAL_ONLY` policy can never be handed a cloud vendor even if a probe offers one.

Because capability is an argument, the whole grid is asserted from `commonTest` on every target:
`AiRoutePolicyDeciderTest` sweeps 3 vendor lists × 2 network × 3 user-setting × 5 thermal and
asserts concrete routes, plus the invariant that a `LOCAL_ONLY` `RunOnDevice` route is never
`isCloudCapable`. **Do not add `allowCloud = true` to a LOCAL_ONLY policy or route local prompts
through `:server`.**

The `allowLocal = false` flag on `openingExplainer` and `positionChat` policies is **load-bearing**: it ensures cloud-first policies never route to an on-device generator even when a capable local model exists. This provides a structural, type-safe guarantee for the cloud route that is checked by `AiRoutePolicyDecider` and pinned by the 90-context invariant test.

- **On-device AI Move Coach:** A Compose panel (`MoveCoachPanel`) that explains **the player's own move**, grounded in the `MoveAssessment` recorded for that ply. Wiring: `GameViewModel.runIdleAnalysis` fires `onMoveCoached(fenBefore, moveRecord)` once it has assessed that move (skipped when the game is over) and the VM exposes an `aiCoachEnabled` flag; `MoveCoachManager` (in `:app`) registers that callback in its `init` and owns the private `triggerCoach(...)` — cancellable, never blocks the move. There is **no** `GameViewModel.triggerCoach`; the VM stays coach-agnostic apart from the callback + flag. The request carries `deterministicHeadline`/`deterministicExplanation` from `DeterministicCoach` plus the ply's code-detected facts (`moveClassName`, `centipawnLoss`, `motifs`), and the headline is never model-authored — `DefaultAiCoachOrchestrator.success` uses `deterministicHeadline` whatever the model returns. **The prompt is no longer a rewrite task and the two halves must keep agreeing on that:** a prompt holding one finished sentence can only produce a reworded copy of it, so `userPrompt` states the facts and the task while `SYSTEM_PROMPT` states the no-invention constraint. `MoveCoachPromptBuilder` also spells motif slugs out (`discovered-attack` → "discovered attack") — a 270M model copies the nearest token, and a raw id in the prompt is a raw id in the panel. **The deterministic sentence stays in the prompt** (`Baseline explanation: "…"`). Dropping it was measured on the iOS simulator bench (2026-12, #224) and was worse on answers shown, blind-audit preference and false claims. The "echo" rejections blamed on it are the model restating the win-chance fact line (`docs/benchmarks/on-device-ai/move-coach-baseline-prompt-2026-12.md`). **The prompt must not ask for a claim the validator rejects:** it omits `The engine preferred X.` on BEST/BOOK (`gradedWithinNoise`; inside 10 cp the gap is noise, which is why `DeterministicCoach` names no alternative there), and it labels motifs `Features of this move:`, not `Tactical features detected:` (a lone `pawn-push` came back as "a pawn push with tactical features"). On Foundation Models that took shown answers from 86 to 162 of ~297 against a same-day control under the same validator, and its blind audit is the first to PASS (53/2/45, 0 hallucinations each; `docs/benchmarks/on-device-ai/foundation-models-coach-prompt-2026-12.md`). That cleared the Layer 4 bar, and iOS attaches it (see the iOS backend note below). **A model is optional; on Android it is Gemini Nano, attached since 2026-12-13.** `AndroidGameViewModel.attachMoveCoachModel` (once per holder) runs `attachGeminiNanoCoach` (`app/src/androidMain/.../movecoach/AndroidMoveCoachModel.kt`) behind `ANDROID_MOVE_COACH_ROLLOUT` (`AndroidMoveCoachPolicy.kt`, `EVERYONE`; `DEBUG_ONLY` and `OFF` are one-line rollbacks, and there is no `PRE_RELEASE` because an internal-track install is the same binary from the same installer as production). Four details are load-bearing. **Nothing touches ML Kit until *Use AI features* and the coach are both on**, and the attach is collected with `collectLatest` over those switches, so turning either off cancels an attempt still waiting on a download. **It checks FULL only and may download it**: `warmup()` on a DOWNLOADABLE device asks AICore to fetch Nano and waits (the owner chose to allow this; the privacy policy says so), and the shared `probeAvailableLocalVendors()` is deliberately not used because it tries FAST first and would fetch both. **`isAppForegrounded` is read per request** from `holder.isForeground`, because AICore refuses to generate in the background (`ErrorCode 30`) and the decider must see "not foregrounded" rather than a generation error. **The Activity hands `AppRoot` the holder's own `AppSettings`**: a second instance over the same store never sees Settings flip a switch, so the attach would wait forever. The Play Store release sends #256's anonymous reports (`distribution = google-play`); debug builds only with `--ez coach_telemetry true`, and benchmark or sideloaded releases never. `MoveCoachManager` renders `DeterministicCoach` directly when no orchestrator is attached, so the panel answers instantly on every platform whether or not a model exists; a model, where one exists, only rephrases. **Two gates used to suppress the panel entirely in that case and either one alone renders a blank panel** — the `orchestrator != null` condition on the `onMoveCoached` callback, and an early return at the top of `launchCoach`. Both are gone and both are pinned by `MoveCoachToneTest`; do not reintroduce either. `AppSettings.aiCoachEnabled` (Settings switch, default on) still gates the whole thing, because off means off. Backed by a shared KMP module `:onDeviceAi` holding the routing policy (`AiRoutePolicies.moveCoachOffline`), prompt builder, validator, and deterministic text in `commonMain`; platform runtimes are injected at the entry points: iOS (Foundation Models, every build), Android (Gemini Nano FULL, every build) and wasm (`?coach=1` only); desktop attaches none. Desktop removed its Qwen3-0.6B path in 2026-11 after the same golden-set measurement (`docs/benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md`). Android attached Gemini Nano on 2026-12-13, after its own blind audit passed. iOS stopped on 2026-08-15, when Foundation Models was measured against the same 100 golden positions as ML Kit and came back faster, more fluent and less truthful (75/100 grounded against 91), and started again on 2026-12-13, after the prompt and validator fixes above took it through the blind audit. Desktop renders `DeterministicCoach`.
  - **Android backend:** **Gemini Nano (ML Kit FULL), attached since 2026-12-13 where the model is ready; every other device runs deterministically.** Cactus is ruled out by measurement, and ML Kit was unattached by decision until its audit passed; the two must not be conflated. Cactus was removed after every model in its catalog was benchmarked on a Galaxy Z Fold 3 and all of them lost to the deterministic text: `gemma3-270m` echoed its own prompt, `qwen3-0.6` needed 20–36 s (every `qwen3-*` is a reasoning model and `/no_think` is inert through Cactus), `gemma3-1b` spent 5–20 s on generic waffle, and `lfm2-700m` was fluent and false — "Nh3 … immediately controls the center" about a knight on the rim, passing every validator gate. On **Game Summary**, which has no response validator at all, `gemma3-1b` invented a bishop sacrifice on move 1 and once answered in German; all three runs were accepted. So no Cactus model ships, nothing downloads, and `GameSummaryManager.enableDeterministic()` composes the turning points instead. **ML Kit/AICore reaches a real model, and the earlier "no AICore on this device" verdict was a client-config bug.** A Pixel 10 Pro XL reports `AVAILABLE` with `baseModelName = nano-v3` under the Google sample's default config *and* under `preference = FULL`; only `preference = FAST` — the one variant this codebase ever constructed — reports `FEATURE_NOT_FOUND: Feature 645`. Measured at 444–734 ms init, 488–574 ms to first token, 3.0–3.9 s complete. **Re-measured on 2026-12-13 with the facts and prompt that passed iOS (#253): PASS from two blind raters, after one validator rule.** AICore now serves `nano-v4-full` (FULL; FAST still reports Feature 645), at about 320 ms to first token and 670 ms complete (p50). The first round was contested: the raters preferred it 95/5 and 91/9 but split 0 against 4 on hallucinations. All four flags were one sentence, "considered the best by the engine", on BEST moves whose facts name an alternative within noise. `validateEngineTopChoiceClaim` now rejects that claim when the facts name an alternative. On a rerun with the rule, the validator showed 171 of 300 answers, and both raters passed it with no hallucinations (98/0/2 and 84/0/16). The rule also hides 15 of the 162 Foundation Models answers in the iOS PASS run, and that verdict still holds without them. All four verdicts are in `evals/audits/history.jsonl`. The sample covers good moves only: on INACCURACY or worse Nano restates the fact lines, and the validator shows 3 of 90. August's motif reattachment ("e4 … because it develops a piece") still occurs, and both the echo rule and `validateBetterMoveAttribution` reject it. See `docs/benchmarks/on-device-ai/gemini-nano-coach-audit-2026-12.md`. The 2026-08 numbers (`nano-v3`, a facts file that graded every Black move BEST) are not comparable. Every older `aicore-nano-fast` and `cactus-android` row on that page predates the fixture fix and measured the harness: `AndroidBenchRunner` used to build every `MoveCoachRequest` with a placeholder `deterministicExplanation` ("This was a strong move.") and no facts at all. On the Pixel it cost no download, because the model was already there. A supported device without it fetches it through AICore the first time the coach is on. Emulators still report `Unavailable` and fall through to deterministic text. **AICore refuses to generate in the background** (`ErrorCode 30`), and the screen timeout is not the whole story — the *keyguard* is what stops the bench activity being resumed, so `svc power stayon usb` does not prevent it. `MainActivity.keepBenchInForeground()` (bench-only) holds `FLAG_KEEP_SCREEN_ON` + `setShowWhenLocked`; without it a locked device produces a full JSONL of sub-second fallbacks that measure nothing. The app attaches it to the Move Coach where FULL is ready — see the wiring note in the Move Coach bullet above. On **Game Summary** the verdict is much closer than on the coach: 12/12 at ~12 s citing exactly the code-chosen turning points, once three of *our* bugs were fixed (see `docs/benchmarks/on-device-ai/game-summary-2026-08.md`). Rerun with the validator on 2026-12-22, it passes all three gates in #231 (0 invented tags, 48/50 accepted, p95 3.7 s), and so does Foundation Models in the iOS simulator (0, 48/50), but 9 of the 48 accepted Android summaries and 15 of the 48 iOS ones are false, mostly by giving the player's better move to the opponent (`docs/benchmarks/on-device-ai/game-summary-2026-12.md`); passing the gates is not a reason to re-attach it. The "AICore repetition loop" in `evals/scorecard.md` was ours, not the model's (`AiTokenOrFinal.Final` carried the accumulated text on top of the streamed tokens). See `docs/benchmarks/on-device-ai/android-model-latency-2026-08.md`.
  - **iOS backend:** **Foundation Models** (Apple Intelligence) via `FoundationMoveCoachBridge` registered into `FoundationModelsBridgeRegistry` from `iOSApp.swift`. Requires **iOS 26.0+** (every Foundation Models call is `@available(iOS 26.0, *)`-gated; the app's own deployment target is 16.0) plus `SystemLanguageModel.default.availability == .available`. Unlike Android/desktop/wasm there is **no build flag or debug/release distinction** — `MainViewController` probes availability at launch on every build and falls back to rule-based text when unavailable (old OS, ineligible device, or Apple Intelligence off in Settings — all surface identically). **It is attached to the Move Coach again since 2026-12-13, in every build including the App Store**, behind `MOVE_COACH_MODEL_ROLLOUT` in `app/src/iosMain/.../movecoach/IosMoveCoachModel.kt` (`EVERYONE`; `PRE_RELEASE` limits it to debug and TestFlight, `OFF` is the kill switch). TestFlight had no testers, so the App Store is where it meets real phones, and the evidence behind it is simulator-only and opening-only (the golden set has no middlegame or endgame positions). Four details are load-bearing. **TestFlight vs App Store is decided at run time** (`appStoreReceiptURL` ends in `sandboxReceipt` on TestFlight), because the App Store binary *is* the promoted TestFlight binary, so no build flag can tell them apart; an unknown receipt reads as App Store. **The model is checked before anything is attached**: `attachFoundationModelsCoach` creates a generator, checks `status()`, and releases it, so an iPhone without Apple Intelligence gets no orchestrator and no spinner on every move. A model still downloading counts as unavailable until the next launch. **Nothing runs until the coach is switched on**: `MainViewController` waits for `aiFeaturesEnabled && aiCoachEnabled` before probing, and the VM gate stops every request after that. **`isAppForegrounded` and the thermal state are read per request** (`UIApplication.applicationState` on the main thread, `NSProcessInfo.thermalState`). **Every request is reported** to `POST /v1/telemetry/move-coach` (`MoveCoachTelemetry` in `:app` commonMain, wire type `MoveCoachTelemetryReport` in `:coachApi`). The report carries the request's shape, never its content: outcome, fallback reason and validator rule as fixed slugs (`fallbackSlug`, `validationRuleSlug`, and `CoachFlowRecorder` is the orchestrator's `benchProbe`), step names, timings, token count, answer length, app/iOS version and iPhone model. There is one more report per launch saying whether the model was usable. App Store and TestFlight builds send it. Debug builds send it only with `CHESS_COACH_TELEMETRY=1`. `isAllowed` is read at send time, because switching the AI features off is itself what cancels the request in flight. This is **declared**: the privacy policy's connections table and summary, and the App Privacy label's Diagnostics → Performance Data (`docs/store/app-store-listing.md`). Adding a field means changing both, and the server's `MoveCoachTelemetryRules` refuses anything outside its slugs, so free text can never reach the log. `server/README.md` → *Monitoring the iOS move coach* has the `curl` and `fly logs` commands. The claim it used to carry — that iOS was the one platform where an on-device model earned its place, measured at 1.8 s for *"e4 is a good move because it controls the center."* — was one sentence about one position. Measured against the same 100 golden positions as ML Kit on identical prompts (2026-08-15): **650 ms** median against 4.4 s and 39 fluency violations against 79, but **75/100 grounded against 91**, an LLM judge preferring the deterministic line **54–46** where it preferred nano-v3 52–48, and a hand read finding **5 of 8** sampled flags real — it calls an inaccuracy a mistake, calls a best move bad (that one, `opening-064`, was the August facts file mis-grading a Black blunder as BEST, so the model was right; see `desktop-qwen3-coach-2026-11.md`), and offers the player's own hanging pawn as the reason the move was good. Where it does not contradict the facts it usually repeats the deterministic sentence verbatim. (That August verdict predates the 2026-12 prompt, facts file and validator; see the Move Coach bullet above for the run that replaced it.) The **Simulator supports it** on an Apple Silicon host with Apple Intelligence enabled, so benchmarking needs no physical iPhone; it does need the real app under `BENCHMARK_MODE`, since the bridge is registered from `iOSApp.swift` and the Kotlin/Native test runner sees no vendors.
  - **Desktop backend:** **none — removed 2026-11.** Desktop offered Qwen3-0.6B-int4 through LiteRT-LM (`litertlm-jvm`) behind `CHESS_ENABLE_COACH=1`. Its first golden-set run through the shipped orchestrator (`docs/benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md`) had the validator accepting it about as often as the deterministic line (81 vs 80 of 100), while a hand read found **31 of the 81 shown answers contradicting the facts** — mostly a win-chance loss read as a gain (*"improved winning chances by 4%"*) and the engine's better move confused with the one played — at 5.7 s a move. The `nothink` file (the same weights with an empty `<think>` pre-filled) answers in 1.4 s and is no more truthful. The path had also not run since #189 moved `litertlm-jvm` to 0.20.0 (Java 25 bytecode, and on JDK 25 its chat template rejects Qwen3's system message): a pre-1.0 runtime behind an env var nothing in CI sets breaks silently, so anything that re-adds one needs a test that actually loads it. Desktop now renders `DeterministicCoach` through `MoveCoachManager` with no orchestrator, as the phones do. What stays is the measurement kit: `GoldenFactsExport` (`:app` desktopTest) and `evals/golden/move-coach-facts-2026-12.json`, so a future model on any platform is compared on identical, correctly assessed prompts. The older files are kept for the runs that replayed them and are wrong in known ways: `move-coach-facts-2026-11.json` credits moves with pins already on the board (#222), and `move-coach-facts-2026-08.json`, which both August phone runs replayed, grades every Black move BEST. A regenerated file also differs by search noise (27 of 100 classes between the 2026-11 and 2026-12 exports, same code and Stockfish), so compare a model with the baseline on one file, never across files.
  - **Wasm backend:** **LiteRT-LM for Web** (`@litert-lm/core`, loaded from the jsdelivr CDN at runtime) running in a **module Web Worker** so inference is off the main thread. The worker script is embedded as a Kotlin string and spawned from a Blob URL (`LitertLmWasmInterop.kt`) — no webpack/resource-packaging changes, mirroring how `FilamentWasmChessRenderer` injects its CDN `<script>`. Uses `gemma-4-E2B-it-web.litertlm` (~2 GB, the only model `@litert-lm/core` officially documents for web), streamed from HF by the LiteRT-LM `Engine.create()` call. Requires **WebGPU** (`navigator.gpu`); on Firefox/Safari `status()` returns `Unavailable` without any network fetch and the orchestrator falls back to `MoveCoachFallback`. Gated behind `?coach=1` on the page URL. Implemented by `LitertLmWasmTextGenerator` in `:onDeviceAi` wasmJsMain.
  - **JS target** (`js(IR){nodejs()}`): still `UnsupportedTextGenerator` — the React Native port has no WebGPU/workers.
- **Game Summary (on-device):** **No `:app` UI since #168 (2026-11-06)** — `GameSummaryManager` and the button were deleted; the description below is the orchestrator's behaviour, plus the wiring as it was, for the benches and the RN consumer. End-of-game counterpart to the coach. `GameScreen`'s game-over popup renders the **Get Coach Summary** button only when `GameSummaryManager.uiState` is `GameSummaryUiState.Hidden` ("ready, idle") — `Unavailable` (the manager's initial state, and where `attachOrchestrator(null)` puts it) renders nothing. Pressing the button feeds `GameActions.toPgn(...)` to `GameSummaryManager.triggerSummary(pgn)` → `DefaultGameSummaryOrchestrator` (45 s `withTimeoutOrNull` for the whole PGN-sized generation). Reuses `moveCoachOffline` and the *same* `VendorRouteExecutor` instance the coach warmed up (the executors cache their generator), so there's no second model load. Two intentional differences from the coach: **no response validator** (any non-blank text is accepted — there are no per-move tags to ground against), and it's **pull-based** (nothing runs until the button is pressed). Because nothing validates it, two guards in the generation path are the only protection the text has, and both were added after they were measured failing: `trimIncompleteSummaryTail` drops a ragged trailing fragment, and `noRepeatNgramSize` is widened to 8 — B15's default of 4 cut real answers at the start of the second *"so this was another small inaccuracy"*, because a summary of three turning points is a parallel list and a parallel list repeats its connectives by construction. **The prompt deliberately does not contain the PGN**, despite `GameSummaryRequest` carrying one: the turning points hold every fact the summary may state, and the raw movetext both tripped Apple's language guardrail (8/12 prompts rejected with *"An unsupported language or locale was used"*, in 15–20 ms) and was the sole source of Android's invented narrative ("in the endgame", "contributed to the loss" on a game with no result). Removing it took iOS from 4/12 to 12/12 and Android's unsourced-claim rows from 6/12 to 0/12. Attached alongside the coach at every entry point (Android: attached on all builds; iOS: same Foundation Models availability probe; desktop/web: same env var/URL param) — where the coach is gated off, `attachOrchestrator` is either called with `null` or never called at all, and both leave/put the manager in `Unavailable`, so the button never appears rather than appearing and silently no-opping. Note it does **not** share the coach's `AppSettings.aiCoachEnabled` Settings switch — that only guards the automatic per-move `MoveCoachManager` callback, so turning the coach off in Settings has no effect on this button. `GameSummaryEvent.Streaming` exists in the model and is rendered by the UI, but `DefaultGameSummaryOrchestrator` currently only emits `Complete`.
- **Rules Q&A (on-device, retrieval):** `RulesQaScreen` + `RulesQaStateHolder` over `DefaultRulesQaOrchestrator`. Corpus is the bundled `onDeviceAi/src/commonMain/resources/rulesCorpus/passages.tsv` (30 passages + header) looked up by BM25 (`BundledRuleLookupTool`). The answerer is an `expect fun defaultRulesQaAnswerer(lookupTool)`: **iOS** = native Foundation Models `Tool` conformance with `NLEmbedding` ranking (same iOS 26+/Apple Intelligence gate as the coach, no separate flag), **Android** = `OnDeviceRulesQaAnswerer` (Kotlin looks up the user's question, and one model turn phrases a cited answer from the top four hits) — the answerer is returned unconditionally, with no initialization probe, so Rules Q&A is active on every Android build. The retrieval floor sits *above* the routing decision, not inside the answerer: `DefaultRulesQaOrchestrator.groundedOrFallback` re-runs `lookupTool.lookup(question)` on **every** give-up path — no route, timeout, generation error, validator veto — so a first launch mid-download answers from the corpus instead of `RulesQaFallback.TEXT`. The orchestrator also keeps the `rulesQaOffline` 20 s `completeMs` budget as a `withTimeoutOrNull` around the answerer: the Android answerer deadlines its own model turn, but **iOS Foundation Models has no timeout of its own**, so removing the outer one strands the Rules screen in `Loading` forever. The timeout was originally removed because expiring it discarded a completed lookup — the fix is the grounded fallback, not dropping the bound. **JS returns `null`** unconditionally. **wasm and desktop** return `RetrievalOnlyRulesQaAnswerer` (rulebook text only, no model; see the web-build note under *No monetization*).

> **Retrieval is never gated on the model, and a retrieval that succeeds is never downgraded to
> `RulesQaFallback`.** Both halves were violated at once and the feature was dead on device while
> `RuleLookupToolTest` stayed green. The lookup used to run *only* on the model's `lookup_rule`
> query, so a 270M model fumbling its JSON meant the corpus was never searched; and the second turn
> had to reproduce an exact `[passage-id]` or `RulesQaResponseValidator` rejected it, discarding a
> correct retrieval. `RulesQaGrounding` (commonMain) is the floor: the retrieved passage rendered as
> a cited answer, used whenever the model's wording fails validation. Only an *empty* retrieval may
> reach the fallback text. `RulesQaGroundingTest` pins this; a retrieval-only test cannot, which is why the original break was invisible. No Settings switch exists for this feature; `RulesQaStateHolder` starts in `RulesQaUiState.Unavailable` whenever the answerer is `null`, and the screen reports itself unavailable rather than rendering a dead input box.
>
> **Before touching the corpus or the scorer, prove retrieval is the failing step.** While the
> feature was dead on device, BM25 already ranked the reported question's correct passage
> first by a wide margin (`draw-dead-position` 9.079 vs `draw-agreement` 5.979 for *"Game is a
> draw when only kings remain?"*) — four commits were spent tuning a step that already worked.
> Reproduce that probe first; the bug is almost always above retrieval.
>
> **The Android answer prompt sees the question's top four BM25 hits, and its example answer is
> content-free.** It saw two until 2026-11, a cap sized for the removed gemma3-270m, plus a
> draw-specific "Yes — … drawn" example the model copied. On a Pixel 10 Pro XL that produced four
> factually wrong, validator-approved answers in every pass. The validator then checked provenance, not
> truth, so this was not visible from its pass rate. `RulesQaFactCheck` now adds a conservative truth check — a table of statements each
> passage rules out (wrong counts, negated rules, wrong piece movement), matched against every
> passage the model was given — and `:evals:scoreDeviceRun -Psurface=rules-qa` re-validates recorded
> answers and lists them as `contradictions`. It does not catch a contradiction it has no row for.
> See `docs/benchmarks/on-device-ai/rules-qa-2026-11.md`.
>
> **No model step chooses the passages, and that was measured (2026-12-22).** A first turn used to ask
> the model for a second lookup query. It took about half of the total time and did not improve the
> answers, so it was removed. The ML Kit Decisions API was tried in its place and not adopted: it was
> slower than no step at all, gave no more useful answers, and was confidently wrong on a question the
> rulebook does not cover. See `docs/benchmarks/on-device-ai/rules-qa-decisions-2026-12.md` before adding
> a step back.
>
> **Two questions are deliberately open here.** The answer turn still asks the model to
> reproduce `[id]` in prose rather than emitting a structured answer envelope; and nothing yet
> records whether Rules Q&A should prefer ML Kit now that Cactus is gone and retrieval answers on its own.
- **Opening Explainer (cloud):** `OpeningExplainerStateHolder.explain(gameState)` runs only for a finished game and posts FEN + first 20 SAN plies + ECO to `:server`. Client (`opening/KtorOpeningExplainerClient.kt`) is `null` unless a base URL is configured — the URL comes from `generateOpeningExplainerConfig` (`CHESS_COACH_BASE_URL` env → `coach.baseUrl` in `local.properties` → empty). Non-2xx/offline/no-URL all surface as a deterministic offline message, not an error state.
- **Position Chat (cloud, streaming):** `chat/ChatScreen` + `ChatViewModel` + `KtorStreamingChatClient` in `:app`, `DefaultPositionChat` in `:onDeviceAi`, `PositionChatService` + the `POST /v1/positions/chat/stream` route in `:server`. Chat is **cloud-only by design**: there is no on-device chat generator, and a `RunOnDevice` decision is treated as "no route" (fallback event). Shares the explainer's base URL and HTTP engine. Fences worth knowing before editing:
  - The server route writes SSE by hand over `respondBytesWriter`, **not** Ktor's `sse { }` plugin — the plugin's builder is GET-only and chat must POST a body. It also emits `: keep-alive` comment lines and needs Netty's `responseWriteTimeoutSeconds` (60) to stay **above** the heartbeat interval; the 10 s default force-closed chats before the first token.
  - The client's `withTimeout(45_000)` around the stream is deliberate belt-and-braces on top of `HttpTimeout`: a `bodyAsChannel()` read inside `execute{}` has not reliably honoured CIO's socket timeout, which hung the UI with no error.
  - `ChatViewModel` keeps a single `streamJob` (Stop cancels it, which must close the TCP connection) and sends the last 6 turns; the server independently caps history at 12 turns / 20 plies / 500 chars.
  - Validation is server-side on the *accumulated* text at stream end; a veto emits `fallback` with `TemplateChatComposer`'s grounded text. `DefaultPositionChat`'s own fallback event is a fixed offline sentence and is **not** retrieval-grounded — don't conflate the two layers.
- `docs/plans/on-device-coach-rag-unification.md` — **partially implemented**; check before assuming either way. Landed: **RAG-1** (per-ply `MoveAssessment` + motifs, persisted on `MoveRecord`, coach subject switched to the player's moves), **RAG-2** (summary ranks turning points by `cpLoss`/`MoveClass` and cites `[move-N]`), **RAG-3** (the per-move line is grounded in the assessment and the headline is computed in code by `DeterministicCoach`), and the Hint-button split-out from **RAG-4**. Landed since: the **counterfactual** half of RAG-4 — `MoveAssessment.bestMoveSan` (resolved by `SanConverter.sanForUci` at analysis time, where the pre-move position is in scope) drives `DeterministicCoach`'s "Nf3 was stronger." tail and reaches the model as `MoveCoachRequest.betterMoveDisplay`. Silent for BEST/BOOK: inside 10cp the gap is engine noise. **Landed in #136: RAG-5 (cross-game habit aggregation)** — `HabitAggregator` walks the player's assessed MISTAKE/BLUNDER moves in `GameHistoryRepository.games`, groups by recurring costly motifs (e.g. `hangs-piece`) across multiple games with a general winning-chances fallback; `HabitNarrator` deterministically phrases headline and explanation; reprojects `fenBefore` + `bestMoveSan` as practice positions; `HabitsManager` built in `AppRoot`, its habits shown at the top of the History screen. Requires no model or network. Not implemented: the rest of RAG-4 (assessment-record retrieval in chat, deterministic-feature query construction) and **RAG-6** (offline chat). Don't document the unimplemented phases as existing behaviour.

- Four conclusions worth knowing before touching the eval system, all measured against gemini-3.6-flash on 100 golden cases:
  - **The provider composer is accepted on 99 of 100 cases.** The old "42% ungrounded" was
    `EvalScorer.scoreOpening` requiring the *literal* string `"development"`/`"center"`, so it scored
    verbatim copying — `TemplateComposer` quotes its passage and scored 0% by construction, while
    every correct paraphrase failed. Grounding is now concept coverage (`ConceptVocabulary`, an
    auditable synonym table) **plus** passage anchoring.
  - **Chat does not visibly stream.** On gemini-3.6-flash: TTFT 10.9 s, then the whole answer in one
    SSE `token` event. On gemini-3.8-flash/`low` (deployed 2026-11-28, now that `stream=true` is
    actually serialized): TTFT 1.8–2.7 s (n=8), then 2–4 `token` events within milliseconds of each
    other — the provider reasons, then emits the short answer at once. Our writer and
    `LlmChatComposer` are both ruled out in tests. Don't describe the shipped experience as
    token-by-token.
  - **`ProviderCostBudget` prices measured expected output (1400 tokens), not the 2048 ceiling**, and
    the default cap is 1.5¢. A thinking model bills ~13× its visible answer, and Gemini reports
    reasoning tokens only in `total_tokens`.
  - **`book-retrieval` is an AUTOMATED eval row** — 100 golden cases must resolve to their ECO from
    the move prefix through the production `InMemoryPassageRepository`. Its book tier is checked
    against the historical SQL reference; related material now uses BM25.
- `docs/plans/hybrid-inference-vendor-adoption-plan.md` outlines the vendor adoption plan for hybrid AI inference.
- `docs/plans/review-fixes-hybrid-inference.md` documents P0 blocking review fixes for the hybrid inference implementation (PR #106) and should be completed before further feature development.

## Hybrid inference & AI

- **App Check is skipped**: The server relies on rate limiting rather than Firebase App Check for abuse prevention.

## Android runtime ownership and insets

- **Maia uses LiteRT `CompiledModel`, not the legacy `Interpreter`.** Keep the bundled
  `litert:2.4.1` CPU runtime: the model works offline on Android devices without Google Play
  services, and changing runtime delivery must be a separate product decision. `LiteRtMaiaRuntime`
  owns a single `Maia-LiteRT` executor; creation, warm-up, writes, run, output readback and native
  teardown all run on it. Reuse its input/output `TensorBuffer`s and close them before the model.
  `close()` queues teardown behind any inference and is idempotent, so Compose disposal never
  blocks the main thread. If cancellation wins while `open()` returns, close the constructed
  model on its owning thread before shutting the executor down. Don't replace this confinement
  with `Dispatchers.Default` plus a mutex: serialization does not keep native work on one thread.
- **Map a staged file, not a copied model buffer.** `BundledMaiaTflite.stage` copies the classpath
  resource atomically into `noBackupFilesDir`, using the pinned model hash in its filename and
  checking its size. This keeps weights out of Auto Backup and lets the runtime map the file.
  One process-wide `Environment` serves the models. Maia stays CPU-only, with two threads;
  no GPU dependency or GPU fallback is needed for this CPU configuration.
- **Preserve numerical provenance during runtime changes.** `MaiaOnDeviceTest` compares every
  logit against `androidDeviceTest/resources/golden/maia-legacy-logits.txt`, captured from the
  pre-migration CPU interpreter on a Pixel 7a. Its fixture is 4,352 logits for the Italian-game
  position in the test at Elo 1500, with a maximum absolute difference below `1e-3`. Keep the
  separate PyTorch move/share checks. Build `:app:assembleAndroidDeviceTest`, install its APK,
  then run `adb shell am instrument -w -e class com.example.myapplication.MaiaOnDeviceTest
  com.example.myapplication.test/androidx.test.runner.AndroidJUnitRunner`.
- **ML Kit has two ownership modes.** `VendorRouteExecutor` caches a generator per preference for
  the process lifetime. `OnDeviceTextGenerator.release()` returns that borrowed generator and must
  not call `GenerativeModel.close()`, or the next Rules Q&A request reuses a closed client.
  Availability probes construct temporary clients and explicitly call the Android generator's
  internal `close()` in `finally`. `MlKitPromptGeneratorTest` checks both lifetimes in
  `:ondeviceai:testAndroidHostTest`; retain both regressions when changing the cache or probe.
- **Keyboard insets need the Activity contract as well as Compose padding.** `MainActivity`
  declares `android:windowSoftInputMode="adjustResize"` and calls `enableEdgeToEdge` before
  `setContent`. Chat and Rules use `imePadding()` inside `SubScreenScaffold`, whose scaffold
  padding is consumed upstream. Avoid adding IME insets to both the scaffold and its children.
- **Audit the merged release manifest.** Dependencies contribute permissions, providers and
  services absent from the thin wrapper manifest. Read `:androidApp:processReleaseManifest`'s
  output before reporting permission or exported-component gaps. A disabled asset-pack service
  is not an active unprotected service, and the launcher activity is intentionally exported.

## Build quirks (don't "clean up")

- `app/build.gradle.kts` contains reflection-based workarounds wiring compose resources into Android assets (`...ComposeResourcesToAndroidAssets` task config and the `mergeAndroidDeviceTestAssets` copy hack). These exist so the androidApp module and device tests can see shared compose resources.
- `androidApp/build.gradle.kts` registers `:app`'s generated compose-resource assets dir as its own assets source and forces every task with "lint" in its name (both `lint*` and `generate*LintModel` — a `startsWith` match would miss the latter) to depend on `:app:copyAndroidMainComposeResourcesToAndroidAssets`, preventing AGP task dependency validation errors during release builds.
- `androidApp` uses `jniLibs.useLegacyPackaging = true` so the Stockfish binary is extracted to `nativeLibraryDir` and can be executed.
- **compileSdk is 37.2 in `:app`, `:androidApp` and `:onDeviceAi`, 37 in `:macrobenchmark`, and 36 in `:chess-core`/`:coachApi`**, and that is not an oversight. SceneView 4.65 and the Jetpack Compose 1.12 it pulls onto the Android classpath declare a minimum compileSdk of 37 in their AAR metadata. `:chess-core` and `:coachApi` don't depend on SceneView and stay on 36. `:onDeviceAi` left 36 for a different reason: its `androidDeviceTest` consumes compose `ui-test-junit4-android` 1.13.0, whose AAR metadata declares `minCompileSdk=37` **and `minCompileMinorSdk=1`** — so three modules needed a *minor* compileSdk, which is why they say 37.2 rather than 37. The DSL differs by plugin: `:androidApp` sets `compileSdkMinor = 2` (a `CommonExtension` property), while the KMP android library extension has no such property and must use `compileSdk { version = release(37) { minorApiLevel = 2 } }`. targetSdk is 37 in `:androidApp` and `:macrobenchmark`. The one exception is `:app`'s device-test APK, pinned to 36 in `withDeviceTestBuilder` — deliberately *below* the app's targetSdk, not matching it — because it otherwise follows compileSdk, and an APK targeting 37 has Android 17 block its connection to `10.0.2.2`, which needs `ACCESS_LOCAL_NETWORK`, so espresso-device can't reach the emulator's gRPC and the rotation tests fail. That pin governs a test APK, nothing shipped; raising it means adding the permission and checking whether Android 17 also wants a runtime grant. CI installs `platforms;android-37.2` explicitly.
- Release builds shrink resources (`isShrinkResources`, AGP 9's R8-integrated shrinker). `android.r8.strictFullModeForKeepRules=false` in `gradle.properties` is **kept on purpose**: strict mode drops the no-arg constructor of ML Kit's `CommonComponentRegistrar`, which `MlKitInitProvider` instantiates by reflection on every launch, so ML Kit's components never register. The comment there lists all three affected classes and the keeps to add before flipping it.
- iOS framework uses `baseName = "ChessApp"`; `embedAndSignAppleFrameworkForXcode` must stay the first build phase with `ENABLE_USER_SCRIPT_SANDBOXING=NO`; simulator device pinned via `iosSimulatorDeviceId` property. The iOS app target links Filament through `iosApp/iosApp/Filament/filament.xcconfig`, which expects the gitignored `iosApp/iosApp/Filament/filament/` xcframework payload from `tools/fetch_filament_ios.sh`.
- Desktop 3D uses the gitignored Filament desktop payload from `tools/fetch_filament_desktop.sh` plus the CMake-built `desktop_filament_bridge` JNI library. Desktop compile output is JVM 21, like every other target: **JDK 21 is the single version the build uses** (daemon via `gradle/gradle-daemon-jvm.properties`, every module's `jvmTarget`/`jvmToolchain`, `:app:run` and `desktopTest`'s scoped launchers, and every CI job's `setup-java`). Don't add a second version — the 11/17/21/24/26 spread that used to be here cost a foojay JDK download per clean build and had no API requirement behind it.
- **`app/webpack.config.d/skiko-no-tail-call.js` + `app/webpack/skiko-no-tail-call.cjs` are what make the web app render in Safari 27.2.** That WebKit (bug 329421, JetBrains CMP-10986) passes an f32/f64 `0` or `1` through a JS tail call into Wasm as NaN once the caller is optimised, and `skiko.mjs` reaches every Skia export through `(...a) => (X = loadedWasm._["X"])(...a)`. Compose then issues no draw calls and the page is white with no error. The loader moves each call into a `try` block; the build fails if a wrapper survives minification or if none matched (a Skiko update that changes the wrappers' shape). Remove it once supported Safari versions carry the WebKit fix.
- **A lost WebGL context reloads the web page** (`wasmJsMain/.../WebGlContextLoss.kt`, installed from `Main.kt`). Skiko 0.156.1 / CMP 1.13 never recover Compose's canvas: no `preventDefault()`, so the browser never restores it, and no rebuild of Skia's `DirectContext` (CMP-10898; the proposed JetBrains/skiko#1373 still needs a `WebGLRenderTarget` follow-up in Compose). The Three.js board shares that context, so after a loss the whole page stayed blank, and with Filament only the overlay board kept drawing. The page now reloads and resumes from `CurrentGameStore`'s autosave. A second loss within 60 s of a reload shows a plain-DOM Reload notice instead, so a GPU that keeps resetting cannot make it loop. The listener is in capture on `document` (Filament's overlay canvas) **and** on Compose's open shadow root: `webglcontextlost` is not composed, so from Compose's canvas it never reaches `document`. `WebGlContextLossTest` loses real contexts, a real `ComposeViewport`'s included, which needs `app/karma.config.d/swiftshader-webgl.js`. Plain ChromeHeadless has had no WebGL since Chrome dropped its automatic SwiftShader fallback, and that launcher now runs every `:app` wasm test. Remove the reload once Compose recovers its canvas by itself.
- Wasm klib incremental compilation is intentionally disabled in `app/build.gradle.kts`. It was Kotlin 2.3.x that crashed the klib export-name checker on incremental wasm recompiles; the toggle survived the 2.4.x bumps **unverified** — nobody has re-tested whether 2.4.20 still needs it, and the failure only reproduces on a *second, incremental* `:app:compileKotlinWasmJs`, which CI never performs. Re-test before deleting it, and don't read its presence as evidence the bug is still live.
- **The new experimental stdlib predicates (`allDistinct`/`allDistinctBy`/`allEqual`/`allEqualBy`, Kotlin 2.4.20) are used in test sources only.** Not a style preference: `:chess-core`, `:onDeviceAi` and `:coachApi` are published to GitHub Packages and the React Native repo compiles against them, so an experimental stdlib call in *main* code becomes a link error (JS/Native) or `NoSuchMethodError` (JVM) for any consumer on an older stdlib. `@OptIn(ExperimentalStdlibApi::class)` covers the source that uses them; it does not cover the consumer's runtime. There is a genuine call site in `chess-core`'s `DrawConditions.kt` (`nonKings.map { … }.distinct().size == 1` is exactly `allEqual()`) that is deliberately left alone for this reason.
- **Mac App Store build (`-Pmac.appStore=true`, `.github/workflows/macos-testflight.yml`, weekly to TestFlight).** It runs in the App Sandbox, and these pieces of it are load-bearing; `docs/mobile-releases.md` has the detail. The packaged runtime must be Temurin (`JvmVendorSpec.ADOPTIUM`), because Homebrew's JDK links `/opt/homebrew` dylibs. ONNX Runtime's dylibs ship in the bundle and `Main.kt` sets `onnxruntime.native.path`, because a library extracted at run time is quarantined and refused. `app/macos/runtime-entitlements.plist` is sandbox + `inherit` **only**, unlike Compose's guide, because `jspawnhelper` starts every child process and is killed on launch otherwise. The `.pkg` comes from `tools/macos/package_app_store.sh`, not `packagePkg`, which re-signs the bundled Stockfish with the inherit entitlements and signs the installer with the installer certificate. Compose copies app resources without their permissions; a `createDistributable` `doLast` restores Stockfish's exec bit. In the store build an artifact transform (`DropJarEntries`) on `desktopRuntimeClasspath` strips the ONNX Runtime jar's `ai/onnxruntime/native/` and the Skiko runtime jar's other-architecture dylib, taking the `.pkg` from 250 to 184 MB. The bundled ONNX dylibs must therefore come from `desktopRuntimeJarsAsPublished` (the unstripped jars), not from `desktopRuntimeClasspath`, or the store build ships no ONNX Runtime and Maia never loads. `-Pmac.appStoreContents=true` applies the same stripping with no signing or store identity, for the local ad-hoc sandbox check in `docs/mobile-releases.md`.
- `gradle.properties` carries two Kotlin 2.4.20 opt-ins: `kotlin.incremental.native=true` (Beta klib IC, local Apple-target builds only) and `kotlin.wasm.compilationMode=multimodule-closed-world-only-in-dev` (per-module wasm binaries for dev builds; production distribution stays `monolith` so the shipped bundle keeps whole-program DCE). Both are one-line reverts.
