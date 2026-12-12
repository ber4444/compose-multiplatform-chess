# Compose Multiplatform chess app with a 3D view mode and AI coaching 

Live on [Google Play](https://play.google.com/store/apps/details?id=io.github.ber4444.chess)
and [Apple TestFlight](https://testflight.apple.com/join/sXp1vXd5), or play chess in your browser at
[compose-chess-web.fly.dev](https://compose-chess-web.fly.dev) (AI coaching features are in the mobile and desktop apps). The web
version is for desktop browsers: on a phone or tablet the page shows only the two store links.

## Setup

**JDK 21 is the only JDK this project needs** — the Gradle daemon, every module's bytecode target, the desktop run/test launchers and every CI job all use it. Gradle auto-provisions it via the foojay resolver if it isn't installed. The desktop 3D renderer uses a native C++ Filament bridge; after a clean checkout run `tools/fetch_filament_desktop.sh` to fetch the gitignored Filament desktop payload before desktop builds.

For the desktop target on Linux, install stockfish first:

```bash
sudo apt install stockfish  # For Ubuntu/Debian
sudo pacman -S stockfish    # For Arch
sudo dnf install stockfish  # For Fedora
```

For the desktop target on macOS:
```bash
brew install stockfish
```

### iOS Setup

macOS, Xcode 26+ (ChessKitEngine 0.7.0 needs Swift tools 6.2), and a working project JDK are required.
1. `tools/fetch_filament_ios.sh`
2. `open iosApp/iosApp.xcodeproj`
3. Run the `iosApp` scheme

The Stockfish engine is bundled automatically. The Filament iOS xcframeworks are fetched separately
because they are large generated dependencies and are intentionally gitignored.

### Mobile test releases

See [weekly releases](docs/mobile-releases.md) for the Codemagic workflows, signing setup,
and schedule for Google Play Internal testing and TestFlight, and for the GitHub Actions workflow
that deploys the web build and the privacy policy in the same weekly slot.

## Architecture & Features

### Modules

The project is split into focused Gradle modules:

- **`:chess-core`** — the Compose-free, platform-agnostic chess engine core (all game rules,
  FEN/UCI/SAN/PGN converters, `GameViewModel`, and the pure-Kotlin 3D-board math/scene mapping). It
  has **no Compose, no russhwolf/Settings, no `java.lang.Process`**. Targets: Android, JVM (desktop),
  iOS (arm64/simulator), **JS (IR)**, and Wasm. Published to GitHub Packages as
  **`io.github.ber4444:chess-core`** (tag-driven: push `chess-core-v*` → `publish-chess-core.yml`
  publishes that version). Consumed by `:app` (below) and by the
  [React Native port](https://github.com/ber4444/react-native-kotlin-multiplatform-chess), so there
  is **no duplicated Kotlin** across the two repos — bump `chessCoreVersion` to pick up core changes.
  Also home to the [perft verification rig](docs/perft.md) — the move generator is proven correct
  against arithmetic ground truth (canonical perft counts + Stockfish cross-check).
- **`:app`** — the Compose Multiplatform app: all UI screens, platform glue, Stockfish bridges, and
  the 3D renderers. Depends on `:chess-core` via `api(project(":chess-core"))`.
- **`:androidApp`** — thin Android application wrapper (manifest, launcher icons) that depends on `:app`.
- **`:onDeviceAi`** — on-device AI orchestration (move coach, rules Q&A, opening explainer, route
  policy) in `commonMain`, with platform-specific LLM runtimes injected (none on Android — the coach is
  deterministic there — Foundation Models on iOS, deterministic fallback on desktop/wasm/JS). Published to GitHub Packages as
  **`io.github.ber4444:onDeviceAi`** (tag-driven: push `on-device-ai-v*` → `publish-on-device-ai.yml`
  publishes both `:onDeviceAi` and `:coachApi` together). Consumed by `:app` and by the
  [React Native port](https://github.com/ber4444/react-native-kotlin-multiplatform-chess).
- **`:coachApi`** — serialization-only KMP wire models (`OpeningExplainRequest`/`Response`, etc.)
  shared by `:onDeviceAi` and the opening explainer service. Published as
  **`io.github.ber4444:coachApi`** because `:onDeviceAi` exposes its types in public signatures
  (OpeningExplainer returns `OpeningExplainResponse`), so consumers need it transitively.
- **`:server`** — JVM Ktor cloud-AI service: the opening explainer (`POST /v1/openings/explain`) and
  the streaming position chat (`POST /v1/positions/chat/stream`), both over the same in-process BM25
  retrieval corpus with deterministic composition; the optional provider composer always validates
  and falls back locally.
- **`:evals`** — rule-based regression suite for AI coach routes: grounding, length, reading level
  and tone, plus an exhaustive routing-invariant sweep.
- **`:perft-mcp`** — a thin stdio [MCP server](docs/perft.md#the-mcp-server-perft-mcp) exposing the
  perft rig as three tools (`run_perft_gate`, `stockfish_divide`, `read_divergence`) for agent-driven
  verification loops. JVM-only; no dependency on `:app` or `:chess-core` (it shells out to gradle +
  stockfish as an adapter, not an engine).

The core↔app boundary is enforced by three seams (don't re-couple them):
  - `Piece` has no `asset` field; `:app` resolves drawables via `PieceAssets.asset()`.
  - Core types have no `@Immutable` (Compose stability hints); `:app`'s compiler re-infers stability.
  - `GameViewModel` takes a `GameSnapshotSink` (core interface), not the russhwolf `CurrentGameStore`;
    `:app` adapts via `CurrentGameStore.asSnapshotSink()`.

Each publishable module's public API surface is documented via KDoc directly in source
(`chess-core/src/commonMain`, `onDeviceAi/src/commonMain`, `coachApi/src/commonMain`) rather than
restated here. Third-party asset and dependency notices live in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

### 3D Rendering Pipeline

```mermaid
graph TD
    subgraph commonMain ["commonMain (Shared)"]
        GS["Game State (GameUiState)"] --> GameScreen["GameScreen (UI)"]
        GS --> FC["FenConverter"]
        
        FC --> FEN["FEN String"]
        FEN --> BM["Board3DSceneMapper"]
        BM --> B3S["Board3DScene (Renderer-Agnostic)"]
        
        GameScreen -. "Toggles 3D view" .-> Renderer
        
        Assets["Assets (chess.glb, IBL .ktx)"] --> Renderer
        B3S --> Renderer
        
        Renderer[["Chess3DBoardRenderer Contract"]]
    end
    
    subgraph Platforms ["Platform-Specific Renderers"]
        Renderer --> Android["Android<br>AndroidSceneViewChessRenderer<br>(Filament / SceneView)"]
        Renderer --> iOS["iOS<br>FilamentIosChessRenderer<br>(Filament / Metal)"]
        Renderer --> Desktop["Desktop<br>DesktopFilamentChessRenderer<br>(Filament / native C++)"]
        Renderer --> Web["Web (Wasm)<br>FilamentWasmChessRenderer<br>(Filament / WebGL)"]
    end

    %% Styling
    classDef common fill:#e3f2fd,stroke:#1e88e5,stroke-width:2px,color:#000;
    classDef state fill:#ffffff,stroke:#1e88e5,stroke-width:1px,color:#000;
    classDef contract fill:#fff8e1,stroke:#ffb300,stroke-width:2px,color:#000;
    classDef platform fill:#fafafa,stroke:#9e9e9e,stroke-width:2px,color:#000;
    
    class commonMain common;
    class GS,GameScreen,FC,FEN,BM,B3S,Assets state;
    class Renderer contract;
    class Android,iOS,Desktop,Web platform;
```

### Gameplay & persistence features

- **Full Chess Rules:** The application covers all standard chess rules and includes a draw-by-agreement flow: the Stockfish engine offers a draw when it evaluates the position as drawish, and you accept or decline.
- **Game Lifecycle & Persistence:** The in-progress game is auto-saved on every move and restored on next launch (board, turn, move list). On game end, the user can **Save game** (to a persisted Game History) and **Share PGN** (platform share sheet / file dialog / download). PGN export is full Standard Algebraic Notation with the Seven Tag Roster; paste a saved PGN into lichess.org "Import game" to validate. A **History** screen lists saved games with a detail view and delete.
- **Per-move assessment (a per-ply centipawn-loss record):** every half-move stores how much it cost
  you. A *centipawn* is a hundredth of a pawn — the engine's unit for "how much better is this
  position" — so a 50-centipawn loss means the move threw away about half a pawn of advantage, and a
  *ply* is one player's move. Concretely, each ply carries a `MoveAssessment` (`cpBefore`,
  `cpPlayed`, `cpBest`, `cpLoss`, a `MoveClass` from BEST/EXCELLENT/GOOD/INACCURACY/MISTAKE/BLUNDER,
  and detected `motifs`), computed by `MoveAssessor` + `MotifDetector` in `:chess-core` and persisted
  on `MoveRecord`. The Move Coach uses those facts to explain each move. `GameHistoryBackfiller`
  fills assessments in for games saved before the feature
  existed. Two caveats worth knowing: the classification thresholds (10 / 30 / 60 / 100 / 300
  centipawns) are calibrated to *Stockfish's* evaluation scale, so swapping engines invalidates
  stored assessments; and the whole record depends on the engine, so assessments are absent when no
  engine is attached.
- **Hint:** A **Hint** button asks the attached engine for the best move in the current position and
  shows it in SAN ("Hint: Try Nf3"). No LLM, no network, no tokens. Two deliberate behaviours: the
  button is **hidden when no engine is attached** (the CPU fallback picks a capture-preferring
  *random* move, which would be confidently wrong advice), and the query runs at
  `EngineDifficulty.HARD` regardless of the opponent's difficulty setting, so a hint on Easy doesn't
  teach a deliberately weakened move. It is disabled on the opponent's turn and during animation,
  and clears on the next move.
- **Cross-Game Habits (B6 / RAG-5):** Aggregates the player's assessed mistakes and blunders
  across recent saved games in `GameHistoryRepository`, grouping by recurring costly tactical motifs
  (`hangs-piece`) with a general lost-winning-chances rate fallback when no single motif recurs
  enough (requiring repetition across multiple games, not multiple blunders in a single bad game).
  Re-projects existing `MoveAssessment` records into practice positions (`fenBefore` plus the
  engine's `bestMoveSan` alternative) with deterministic narration (`HabitNarrator`). Requires no
  model or network calls on any platform. Shown at the top of the **History** screen.
- **Engine Difficulty:** A persisted Easy / Medium / Hard / Max setting (in **Settings**) weakens or strengthens Stockfish play via the UCI `Skill Level` option and a per-move think-time budget. Applies to the Stockfish engine on every platform.
- **Settings & Navigation:** A minimal multiplatform navigation host (`AppRoot`) switches between the game, **History** (saved games, with cross-game habits on top), **Settings**, **Rules** and **Chat** screens, plus **Open-source licences** under Settings. Settings holds four persisted controls: the 3D-board toggle (default on), the engine-difficulty selector, the AI Move Coach toggle (default on), and the **player side** selector — you can play as Black, in which case the engine opens.

### Board rendering, engines & verification

- **3D Board View:** The app features a playable 3D board with shared camera, tap-to-move, ray picking, and move animation logic. Desktop, iOS, and web share `FilamentEncodedChessRenderer` for FEN-to-scene, camera, selection, and transition state; their platform peers only own the Filament surface. Android uses Filament through SceneView (the visual reference); iOS uses **Metal-native Filament** through a Swift/Obj-C++ `CAMetalLayer` bridge; desktop uses **native C++ Filament** with a headless swap chain and RGBA readback into Compose; web uses **Filament (Wasm)** loading the same `chess.glb` Android uses. See `docs/plans/web-graphics-spike-result.md` and `docs/plans/ios-filament-spike-result.md` for the spike verdicts.
- **Stockfish Engine Integrations:**
  - **Android:** Pinned to Stockfish 17, as the Stockfish 18 binary exceeds GitHub's 100 MB file limit.
  - **Desktop:** Relies on system-installed binaries (e.g., via `apt` or `brew`).
  - **Web (Wasm):** Uses a lightweight `stockfish-18-lite-single.js` running in a Web Worker.
  - **iOS:** Wraps `ChessKitEngine` using an async-sync bridge and utilizes NNUE via `EvalFileSmall`.
  - **Concurrency:** UCI is a stateful single-conversation protocol, so `BaseStockfishEngine`
    serializes every exchange behind a `Mutex`, so that overlapping callers (move + evaluation +
    draw-offer assessment + hint) cannot interleave `go`/`bestmove` lines on one stdin/stdout pair
    and read each other's replies.
- **Perft Verification Rig:** The move generator is proven correct against arithmetic ground truth — [canonical perft counts](https://www.chessprogramming.org/Perft_Results) for six standard positions, plus a Stockfish `go perft` divide-diff cross-check over a seeded random walk of arbitrary midgame/endgame positions. The rig runs in CI on every PR and nightly (deep tier). A pure top-level `applyMove` (extracted from `GameViewModel.deriveNewGameState`) makes the generator testable to perft depth without ViewModel side effects. An optional MCP server (`:perft-mcp`) exposes the rig as tools for agent-driven verification loops. See **[docs/perft.md](docs/perft.md)** for the full walkthrough.

## AI features

Four AI features in the app share one seam — `:onDeviceAi` owns the route policies, prompt builders, validators
and deterministic fallbacks; `:app` owns the UI and injects the platform runtime. They differ in
where inference runs and what leaves the device:

| Feature | Where it appears | Route & policy |
|---|---|---|
| **Move Coach** | Panel below the board, after your move is answered — the deterministic explanation of that ply's `MoveAssessment`, phrased by a model only where one is attached | On-device; `AiRoutePolicies.moveCoachOffline` — `LOCAL_ONLY`, 0¢ |
| **Rules Q&A** | **Rules** screen | On-device retrieval **and** generation; `AiRoutePolicies.rulesQaOffline` — `LOCAL_ONLY`, 0¢ |
| **Opening Explainer** | Game-over popup | Cloud; `AiRoutePolicies.openingExplainer` — `PUBLIC_OR_SYNTHETIC`; server cost cap defaults to 1.5¢ |
| **Position Chat** | **Chat** screen, any number of turns mid-game | Cloud SSE; `AiRoutePolicies.positionChat` — `PUBLIC_OR_SYNTHETIC`; server cost cap defaults to 1.5¢ |

Everything is free — there are no purchases, subscriptions or paywall. The AI features are
experimental, and charging for them was not justified at their current quality. Where a build cannot
run a surface at all — no coach orchestrator, no `coach.baseUrl`, no rules answerer — the surface is
hidden (Opening Explainer) or says why it is unavailable (Rules, Chat) rather than
showing a control that does nothing.

Only the two cloud policies set `allowCloud = true`, and they carry public chess data only (FEN, SAN
move list, bounded conversation history — no user identifiers, no free-form PII). The two
on-device policies are `LOCAL_ONLY` with a 0¢ budget, so `AiRoutePolicyDecider` can never hand them a
cloud route.

**Availability per platform** — the on-device surfaces are gated differently on each target; there is
no single switch that turns "AI" on or off everywhere:

| Feature | Android | iOS | Desktop | Web |
|---|---|---|---|---|
| **Move Coach** | Deterministic on all builds | Deterministic on all builds | Deterministic on all builds | Deterministic by default. Add `?coach=1` in a browser with WebGPU to enable LiteRT-LM |
| **Rules Q&A** | Corpus retrieval on all builds, with ML Kit generation when the availability probe finds an eligible AICore model | Foundation Models on eligible iOS 26+ devices, with Apple Intelligence enabled | Unavailable: `defaultRulesQaAnswerer` returns `null`, and the **Rules** screen reports itself unavailable rather than rendering a dead input box | Unavailable, same as desktop |
| **Opening Explainer**, **Position Chat** | A `coach.baseUrl` / `CHESS_COACH_BASE_URL` baked in at build time — identical precedence on all four targets (see [App-side wiring](#opening-explainer-service)) | ↑ | ↑ | ↑ |

On top of its platform gate, **Move Coach** also honours the persisted **Enable AI Move Coach**
switch in Settings (`AppSettings.aiCoachEnabled`, default on). It guards only the automatic per-move
trigger. Neither Rules Q&A nor the two cloud surfaces has a Settings switch.

**On-device runtimes**, injected at the entry points through the `OnDeviceTextGenerator` /
`VendorRouteExecutor` seam:

| Target | Runtime | Model |
|---|---|---|
| Android | ML Kit/AICore for Rules Q&A | The availability probe checks FAST and FULL. The Move Coach uses `DeterministicCoach`. See `docs/benchmarks/on-device-ai/android-model-latency-2026-08.md` |
| iOS | Foundation Models, via `FoundationMoveCoachBridge` registered into `FoundationModelsBridgeRegistry` from `iOSApp.swift` | The system model. Every Foundation Models call is individually `@available(iOS 26.0, *)`-gated; the app's own deployment target is 16.0, set by ChessKitEngine |
| Desktop | None. Qwen3-0.6B via LiteRT-LM (`litertlm-jvm`) shipped behind `CHESS_ENABLE_COACH=1` until 2026-11 and was removed after losing to the deterministic coach on the golden set | See `docs/benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md` |
| Web (Wasm) | `@litert-lm/core` loaded from the jsdelivr CDN at runtime, running in a module Web Worker so inference stays off the main thread | `gemma-4-E2B-it-web.litertlm`, ~2 GB — the only model `@litert-lm/core` documents for web. Without WebGPU the generator reports unavailable and the orchestrator falls back to `MoveCoachFallback` |
| JS (`js(IR)`) | `UnsupportedTextGenerator` — the React Native port has no WebGPU or workers | — |

<a name="ai-routing"></a>
**How the cloud/on-device split is enforced.** `AiRoutePolicyDecider.decide(policy, context)` in
`commonMain` is the single routing authority, and its decision *carries* the chosen runtime:
`Decision.RunOnDevice(route: VendorRoute)`. There is no second step in which a route could be picked,
so no platform code can reach a different conclusion than the policy allows. The platform `actual`s
have two narrow jobs and never see an `AiRoutePolicy`:

- `probeAvailableLocalVendors()` reports **what this device can run**, as an ordered
  `List<VendorRoute>` on `AiContextSnapshot` (Android returns ML Kit alone, so the
  "no AICore on this device" fallback is a list entry rather than a hidden branch).
- `VendorRouteExecutor.execute(route)` builds **the one generator it is handed** — an exhaustive
  `when` with no `else`, which throws if it is ever given another platform's route.

Because device capability is an *argument* rather than an `expect val`, every platform's routing is
asserted from `commonTest` on every target: `AiRoutePolicyDeciderTest` sweeps 3 vendor lists × 2
network × 3 user-setting × 5 thermal states, asserts the concrete route each context yields, and pins
the invariant that a `LOCAL_ONLY` policy never produces a route whose `isCloudCapable` is true —
backed by `AiRoutePolicy.permitsCloud()`, the one predicate that answers "may this policy go
off-device at all."

**Per-surface details** beyond the tables above:

- **Move Coach** — explains **your own move**, grounded in the per-ply centipawn-loss record for that
  move — how much it cost you, from `cpLoss`, `MoveClass` and motifs (see **Per-move assessment**
  under [Gameplay & persistence features](#gameplay--persistence-features)): code detects, the model
  only narrates. `GameViewModel` exposes an
  `onMoveCoached` callback, fired after the engine's reply is applied and skipped when that reply
  ends the game; `MoveCoachManager` in `:app` registers it and runs a cancellable job that never
  blocks the move. The response validator enforces a 300-char bound, forbidden phrases and grounding,
  and a rejection emits the deterministic line immediately — there is no retry. See
  [On-Device AI Architecture](docs/on-device-ai-architecture.md) for the prompt and routing internals.
- **Rules Q&A** — retrieval and generation both stay on-device. The corpus is a bundled 30-passage
  FIDE/Wikibooks adaptation (`onDeviceAi/src/commonMain/resources/rulesCorpus/passages.tsv`) looked
  up with BM25 (`BundledRuleLookupTool`); see
  `docs/benchmarks/on-device-ai/rules-qa-retrieval-decision.md` for why BM25 rather than a bundled
  embedding model. iOS uses a native Foundation Models `Tool` conformance with `NLEmbedding`
  query-time ranking. Android starts with BM25, then lets an available ML Kit model refine
  the lookup and phrase an answer. The retrieved passage supplies the answer when model output
  is unavailable or fails validation.
- **Opening Explainer** — the app posts the FEN plus the first 20 SAN plies to
  `:server`, which retrieves grounded passages and composes a 2–3 sentence explanation. The app
  gives the request up to 25 seconds and offers Retry if it times out or fails.
  See [Opening explainer service](#opening-explainer-service).
- **Position Chat** — cloud-only by design: there is no on-device chat generator, and an on-device
  route decision is treated as "no route". `KtorStreamingChatClient` uses `preparePost{}.execute{}` +
  `bodyAsChannel()`. **Stop** cancels the in-flight request, including between chunks when the
  provider delivers incrementally. **Retry** re-sends the turn,
  with `ChatViewModel` holding a single `streamJob` so at most one stream is live. It sends the last
  6 turns (`MAX_HISTORY_TURNS`) plus at most 20 SAN plies; the server caps history independently and
  re-pins retrieval every turn, so trimming old turns cannot let the grounding drift. A slow first
  token is bounded twice: `HttpTimeout` (10 s connect / 30 s socket / 60 s request) plus an
  engine-independent 45 s `withTimeout` around the whole turn. Server-side streaming, validation and
  fallbacks: [Position Chat service](#position-chat-service).

#### No first-run model download

Android ships no on-device model and downloads none. Every model in the Cactus catalog was
benchmarked on a Galaxy Z Fold 3, and all of them lost to the deterministic text on latency, on
truth, or both — up to 36 s to answer, and in one case a fluent claim that a knight on h3 "controls
the center".

The Move Coach answers instantly from `DeterministicCoach`. ML Kit/AICore remains wired but dormant: it costs
no download, reports `Unavailable` on every device tested, and lights up by itself if a device ever
provisions the feature.

See [the benchmark](docs/benchmarks/on-device-ai/android-model-latency-2026-08.md) for the numbers,
the raw outputs, and why AICore cannot be tested on an emulator.

#### Fallback states

A fallback is not one state. `AiRoutePolicyDecider.FallbackReason` is sealed, reaches the UI typed,
and `movecoach/FallbackPresentation` maps it to exactly three designed outcomes:

| Presentation | Reasons | What the user sees |
|---|---|---|
| `Silent` | no local model, offline, no route, backgrounded, validator veto, **CRITICAL thermal** | Ordinary coach text, no error chrome — the deterministic line is the product, not a failure message |
| `Labeled` | quota exhausted | A one-line note, because waiting changes the outcome |
| `Retryable` | timeout | The note plus a **Retry** button (`MoveCoachManager.retry()` replays the last request) |

The CRITICAL-thermal row is the guarantee worth naming: an overheating device degrades to the
deterministic coach and **never renders a dead panel**. That holds only because the orchestrator's
fallback text is always non-blank, which `DefaultAiCoachOrchestratorTest` pins. Adding a
`FallbackReason` is a compile error in `FallbackPresentation.of` until someone chooses its state.

### Position Chat service

The position-chat streaming endpoint is part of the same `:server` Ktor service as the opening
explainer. It is the interactive counterpart: where the explainer answers *once* at game-end, the
chat answers *repeatedly* during a game over SSE. The endpoint and client support incremental
tokens. With `gemini-3.8-flash` at `low` reasoning (deployed 2026-11-28) the first visible text
arrives after 1.8–2.7 s (n=8), and the short answer then lands in 2–4 token events within a few
milliseconds of each other: the provider reasons first and emits the answer at once, so it reads as
a fast whole answer rather than a typed-out one. The previous deployment (`gemini-3.6-flash`,
provider-default reasoning) took about 10.9 s to first visible text.

**Endpoint** — `POST /v1/positions/chat/stream` (SSE)

The request body is a `PositionChatRequest` (FEN, SAN move list ≤ 20 plies, bounded conversation
history ≤ 12 turns, user message ≤ 500 chars). The response is a stream of `data: <json>\n\n`
SSE records, each a `ChatStreamEvent`:

| `type` | Meaning |
|---|---|
| `token` | Append the `text` field to the in-flight reply |
| `done` | Turn complete and validated; `composerId` identifies the producer (`llm-chat-v1` or `template-chat-v1`) |
| `fallback` | Validation failed; replace any streamed tokens with the deterministic `text` |
| `error` | Stream failed before producing any validated text |

**Architecture** — `StreamingChatComposer` → `LlmChatComposer` (provider) → `PositionChatValidator`
→ SSE. The provider call uses `stream: true`; the parser handles both streamed
`choices[].delta.content` SSE lines (terminated by `data: [DONE]`) and one-shot
`choices[].message.content` completions (providers may respond to a `stream: true` request this
way). The deployed provider currently yields one whole-answer event; `chat-provider-oneshot` and
`chat-provider-single-delta` logs distinguish the two upstream shapes. The validator runs the same
grounding rules as the opening explainer on the
*accumulated* text at stream end; a veto emits a `fallback` event. `TemplateChatComposer` is the
zero-cost deterministic fallback.

The route writes SSE by hand over `respondBytesWriter` rather than through Ktor's `sse { }` plugin:
as of Ktor 3.5.0 that builder is GET-only (all four overloads bind `HttpMethod.Get`) and chat has to
POST a body (FEN + bounded history), which also rules out the plugin's `Heartbeat.eventProvider`.
Two settings keep a slow first token from looking like a dropped connection: a hand-rolled periodic
`: keep-alive` comment line (spec-defined as ignorable, so neither client parses it as an event)
while the composer is still thinking, and `responseWriteTimeoutSeconds = 60` on the Netty connector,
which must stay above both the heartbeat interval and a thinking model's time-to-first-token.

**Runtime configuration** — the chat endpoint shares the database, embedding model, and the whole
`COACH_LLM_*` provider/pricing block with the opening explainer (see the table in
[Opening explainer service](#opening-explainer-service)). One variable is chat-specific:

| Variable | Required | Purpose |
|---|---|---|
| `COACH_LLM_CHAT_MAX_OUTPUT_TOKENS` | no (default 2048) | Output-token budget for the chat composer, checked against `COACH_LLM_MAX_USD_CENTS` before calling the provider. Larger than the explainer's budget so a *thinking* provider model has room to reason before it emits visible content; a truncated, uncited fragment fails validation |
| `COACH_LLM_MAX_USD_CENTS` | no (default 1.5) | Per-call cost ceiling in US cents — shared with the opening explainer; the chat route checks it independently against the token budget above |
| `COACH_LLM_MAX_USD_CENTS_PER_DAY` | no (default 250) | Aggregate daily ceiling — genuinely shared: one `SpendLedger` instance covers both routes, because one provider bill does |

Raising `COACH_LLM_CHAT_MAX_OUTPUT_TOKENS` without also raising `COACH_LLM_MAX_USD_CENTS` will
silently push every turn over budget onto the template composer.

**App-side wiring** is shared with the opening explainer — same base-URL precedence
(`CHESS_COACH_BASE_URL` → `coach.baseUrl` → empty) and the same per-platform HTTP engine; see
[App-side wiring](#opening-explainer-service) below. An empty base URL means no chat client at all,
and every turn answers with the client-side offline line.

The endpoint is already present in the deployed `:server` image; no separate deployment step is
needed if the server is already running. Re-deploy with `fly deploy . --config server/fly.toml` to
pick up any chat-related server changes.

### Opening explainer service

The opening explainer is one of the two AI features allowed to leave the device (the other is
[Position Chat](#position-chat-service), which shares this service). A finished game sends the
opening moves (FEN + first 20 SAN plies + ECO) to a small cloud service, which retrieves relevant
opening passages from the bundled text corpus and composes a 2–3 sentence explanation. The app never sends
anything that identifies a user — only public/synthetic chess position data.

The service contract is [server/openapi.yaml](server/openapi.yaml) — the source of truth for the two
endpoints (`POST /v1/openings/explain` and `GET /health`). A swagger-request-validator contract test
in `:server:test` validates real responses against it. The spec is hand-written rather than generated
from the routing tree, since a contract generated from the implementation cannot catch server drift.

**Architecture** — two AI endpoints, one in-process text index, no runtime database:

- **Retrieval** — exact longest SAN-prefix match identifies the opening. A pre-tokenized BM25
  index ranks additional references, preserving book passages first and reserving one available
  slot for a relevant concept passage before ECO-scoped and then global matches. Once moves are
  on the board, every book passage returned is a line the game played, never a continuation or
  a sibling line of the same ECO. At most four passages are returned; words with no matches do
  not manufacture unrelated references.
  Both services depend on the text-only `PassageRetriever` interface. No embedding model, ONNX
  Runtime, remote embedding API, or database is needed to answer a request.
- **Composition** — `TemplateComposer` (default, deterministic, zero model cost) stitches the
  retrieved passages into grounded sentences. `LlmComposer` calls an OpenAI-compatible provider API
  only when `COACH_LLM_API_KEY` is set; it validates the LLM output with the same grounding rules as
  the on-device coach (forbidden phrases, max length, citation + token overlap) and falls back to
  `TemplateComposer` if validation fails — unvalidated prose is never returned.
- **Corpus** — `server/corpus/` holds five CC0 ECO TSVs from `lichess-org/chess-openings`
  plus curated concept notes. `:server:buildCorpusIndex` packages text and structured ECO/move
  keys into a version-2 `corpus-index.bin` (3,807 rows, about 1.6 MiB). Docker builds it without
  downloading a model. Boot fails if the artifact is missing, truncated, or from the old format;
  rebuild the image when updating code or corpus.
- **Grounding checks** — `InMemoryRetrievalGroundingTest` checks the eight known opening probes
  without Docker; `LexicalRetrievalTest` checks concept questions with and without opening history.
  The `book-retrieval` eval exercises the production repository against 100 golden openings.
  The historical Postgres vector implementation remains only for reference and seeding tools;
  its Docker-backed tests still check exact book precedence and ordering against production.
  Related-passage ranking intentionally differs from the old vector ranking.
- **Comparison tools** — `:server:compareRetrieval` runs the former MiniLM algorithm and BM25 on
  the same corpus and fixed opening/concept/paraphrase probes. It needs `COACH_EMBEDDING_MODEL`
  and `COACH_EMBEDDING_VOCAB` pointing to the pinned model/vocab (revision
  `5641a7880f40ebf4035d05e60c5f9b7a9c272c84`). ONNX lives only in the optional `retrievalTools`
  source set. `:server:verifyModelFreeRuntime`, also required by `installDist` and CI, rejects it
  on the deployed runtime classpath. `:server:seed` uses that optional tooling for the historical
  Postgres/vector reference; it is not part of deployment.

**Runtime configuration** is read only from environment variables (no secrets are committed):

| Variable | Required | Purpose |
|---|---|---|
| `COACH_CORPUS_INDEX` | no (default `corpus-index.bin`) | Version-2 text corpus and opening keys generated at image build time. Boot fails if missing or incompatible |
| `PORT` | no (default 8080) | HTTP listen port |
| `COACH_LLM_API_KEY` | no | Enables the paid LLM composer when set (with the two price vars below) |
| `COACH_LLM_API_URL` | no | OpenAI-compatible chat completions endpoint |
| `COACH_LLM_MODEL` | no | Model name (default `gpt-4.1-mini`) |
| `COACH_LLM_REASONING_EFFORT` | no | Optional OpenAI-compatible reasoning effort, e.g. `low` for Gemini 3.8 Flash; omitted when unset, preserving provider defaults |
| `COACH_LLM_INPUT_USD_PER_MILLION` | no | Input token price — required to enforce the configured per-call ceiling |
| `COACH_LLM_OUTPUT_USD_PER_MILLION` | no | Output token price — required to enforce the configured per-call ceiling |
| `COACH_LLM_MAX_USD_CENTS` | no (default 1.5) | Per-call cost ceiling in US cents. Checked against the prices above *before* the request; over budget falls back to the template composer. Raise it if you raise the model's output-token budget |
| `COACH_LLM_MAX_USD_CENTS_PER_DAY` | no (default 250) | **Aggregate** cost ceiling in US cents per rolling 24 h, shared by both cloud routes. Past it every request serves the deterministic composer with `finishReason = budget_exhausted`. `0` is the kill switch (spend nothing); there is no "unlimited" spelling — set an absurd number for that |
| `COACH_ALLOWED_ORIGINS` | no | Comma-separated hostnames for CORS (e.g. `chess.example.com`; schemes added by server) |
| `COACH_CORPUS_DIR` | no (default `corpus`) | Build/tooling only: directory holding the corpus TSVs and concept notes |

Runtime variables are shared with the [position-chat route](#position-chat-service);
`COACH_CORPUS_DIR` is used only while building the corpus or running optional tools.

On Fly.io the runtime detects `FLY_APP_NAME` and uses Fly Proxy's `Fly-Client-IP` header for the
bounded, expiring in-process request limiter (30 req/min per client). Outside Fly, the direct peer
address is used.

**App-side wiring** — the cloud client is injected from `:app` (`KtorOpeningExplainerClient`), never
hardcoded to prod. The base URL comes from build config, resolved in this precedence:

1. `CHESS_COACH_BASE_URL` environment variable (CI / deploy builds)
2. `coach.baseUrl` key in `local.properties` (local development)
3. empty string (default — the client is `null`, so the explainer shows offline guidance)

The `generateOpeningExplainerConfig` Gradle task generates an `internal const val
OPENING_EXPLAINER_BASE_URL` from whichever source is set. When the URL is empty, offline, or the
service returns non-2xx, `DefaultOpeningExplainer` produces a deterministic fallback — surfaced as a
normal product state in the panel.

#### Deploying to Fly.io

The service is packaged as a two-stage Docker image (`server/Dockerfile`): the build stage runs
`./gradlew :server:installDist` and packages the text corpus, and the
`eclipse-temurin:21-jre-jammy` runtime stage carries the application and corpus file. No model or
vocabulary is downloaded or copied. `server/fly.toml` configures the app
(`compose-chess-opening-coach`, region `sjc`, `shared-cpu-1x`/512 MB, health check `GET /health`).
Its `dockerfile` path is
resolved relative to `server/`, the directory holding `fly.toml` — not the build context.

**The service is stateless and scales to zero.** It holds its whole retrieval corpus in memory, so
`min_machines_running = 0` with `auto_stop_machines = "suspend"` costs nothing between requests; a
cold wake is a handled state, since both clients fall back to deterministic offline text on a
timeout. Set `min_machines_running = 1` when real traffic makes the wake latency matter — that is a
latency decision, not a cost one. See [Running costs](#running-costs).

No credential is committed — the base URL below is a public hostname, but every secret
(`COACH_LLM_API_KEY`) stays a Fly secret. Deployment is intentionally a human step:

```bash
# 1. Create the Fly app (does not deploy yet)
fly launch --no-deploy --config server/fly.toml

# 2. Deploy the service. There is no database step: the corpus is embedded during the image
#    build, so a deploy ships the index and the code together and they cannot fall out of sync.
# Note: The `.` is required to set the build context to the repository root so it can find gradlew.
fly deploy . --config server/fly.toml

# 3. Verify the service is live. `corpus.ready` and `rowCount` come from the baked index's own
#    manifest, so this is also the check that the index shipped intact.
curl https://compose-chess-opening-coach.fly.dev/health
# → {"status":"ok","releaseVersion":"…","corpus":{"ready":true,"rowCount":3807,…}}

# 4. Collect diagnostics for R-1 hand-review (before testing with the app):
tools/collect_cloud_samples.sh https://compose-chess-opening-coach.fly.dev
# → inspect the written samples directory and record the verdict

# 5. Point the app at it (local dev via local.properties, or CI/deploy via env var):
echo "coach.baseUrl=https://compose-chess-opening-coach.fly.dev" >> local.properties
# or: export CHESS_COACH_BASE_URL=https://compose-chess-opening-coach.fly.dev

# 6. Verify retrieval end to end (eight real openings; sends eco = null like the real clients):
tools/verify_opening_retrieval.sh
# → each row should show the expected ECO and `wrong ECO retrieved: 0/8`

# 7. (Optional) Enable the paid LLM composer for richer prose. Set the cost cap explicitly,
#    sized as described below:
fly secrets set --app compose-chess-opening-coach \
  COACH_LLM_API_KEY=… \
  COACH_LLM_API_URL=https://api.openai.com/v1/chat/completions \
  COACH_LLM_MODEL=gpt-4.1-mini \
  COACH_LLM_INPUT_USD_PER_MILLION=0.40 \
  COACH_LLM_OUTPUT_USD_PER_MILLION=1.60 \
  COACH_LLM_MAX_USD_CENTS=2.5   # see the sizing note below; 1.5 is the built-in default
  COACH_LLM_MAX_USD_CENTS_PER_DAY=250   # aggregate rail across BOTH routes; 250 is the built-in
                                        # default. Set it explicitly: this endpoint is open, and
                                        # this is the only limit an attacker cannot widen by
                                        # changing IP. `0` turns the provider off entirely.
```

> **`COACH_LLM_MAX_USD_CENTS` is a per-request ceiling on *expected* cost.**
> `ProviderCostBudget.admits()` prices each request before calling out, charging
> `expectedOutputTokens` plus the input prompt. That constant is **1400**, measured — not the ~100
> tokens of visible answer: `./gradlew :evals:run` against gemini-3.6-flash (100 opening calls,
> 2026-08-05) billed p50 **1344**, p90 **2011**, max 2044 output tokens per call, because a thinking
> model's deliberation is billed at the output rate and is roughly 13× the reply. Compute yours as
> `(prompt_chars / 3 × input_price_per_M + 1400 × output_price_per_M) / 1e6 × 100` cents — about
> 0.25¢ at the gpt-4.1-mini prices above, about 1.15¢ at gemini-3.6-flash's 1.50/7.50. The built-in
> default is **1.5¢**, sized to admit both.
>
> It previously charged the full `maxOutputTokens` (2048) instead, ~11× an ordinary call, so the cap
> had to be set an order of magnitude above intended spend before *any* call was permitted — at this
> very default, every request was rejected before the network and the composer silently served
> template text (`opening-provider-skipped budget` in the logs). The ceiling is still enforced: the
> provider is sent `max_tokens`, and a configuration whose worst case exceeds
> `ProviderCostBudget.WORST_CASE_MULTIPLE` × the cap is refused outright.
> Recalibrate `expectedOutputTokens` from the `billed output tokens` figure that
> `./gradlew :evals:run` writes into the `local-llm-compose` scorecard note.

> **`COACH_LLM_API_URL` and `COACH_LLM_MODEL` must come from the same provider.** The URL defaults to
> `api.openai.com`, so set it explicitly for any other host, and list what that host serves with
> `curl -s -H "Authorization: Bearer $KEY" "${URL%/chat/completions}/models"`.

The deployed base URL, verified against `GET /health` (returns `ok`):

**https://compose-chess-opening-coach.fly.dev**

Point the app at it with `coach.baseUrl=https://compose-chess-opening-coach.fly.dev` in
`local.properties`, or `CHESS_COACH_BASE_URL` for CI/deploy builds — the precedence is listed under
[App-side wiring](#opening-explainer-service). Both cloud surfaces (Opening Explainer and Position
Chat) share this one base URL.

> **Security Note:** This endpoint is **unauthenticated and open** — client attestation such as
> Firebase App Check is an Android/Firebase primitive and does not cover the four client targets
> here. Android has Play Integrity, iOS has App Attest and the web has reCAPTCHA/Turnstile, but the
> **desktop JVM build has no attestation primitive at all** and carries the base URL in its own jar,
> so attestation can bound three targets out of four and none of `curl`.
>
> Three rails bound the spend instead, and they bound different things — the third exists because the
> first two, alone, do not bound the bill:
>
> | Rail | Bounds | Configured by |
> |---|---|---|
> | `ProviderCostBudget` | one request | `COACH_LLM_MAX_USD_CENTS` (default 1.5c) |
> | `FixedWindowRateLimiter` | one caller | 30 req/min per client IP |
> | `SpendLedger` | **the sum** | `COACH_LLM_MAX_USD_CENTS_PER_DAY` (default 250c) |
>
> Multiply the first two and the reason for the third is arithmetic: 30 requests/minute at 1.5c is
> about **$27/hour from one IP**, and nothing capped the total across IPs. The ledger reserves the
> expected cost before each provider call and settles it against reported usage afterwards, so both
> cloud routes together cannot exceed the daily cap; past it they serve their deterministic
> composers and say so (`finishReason = budget_exhausted`, and `opening-provider-skipped ledger` /
> `chat-provider-skipped ledger` in the logs — first refusal and every hundredth, so the flood that
> trips the cap cannot also flood the log). It is in-process and resets on restart, which suits a
> machine that scales to zero; a durable ledger would need the database this service deliberately no
> longer has. It is **not** an authentication substitute — it converts an unbounded bill into a
> bounded one, and a determined abuser still gets the day's budget.

#### Running costs

The Aug 2026 Fly invoice for this service, at zero users and occasional testing, was **~$10.12/month**:
two always-on `shared-cpu-1x` machines ($4.79), 768 MB of additional RAM (~$3.75), a 10 GB volume
($1.55) and snapshots ($0.03). None of it was driven by traffic. Three changes removed most of it:

| Change | What it was | What it is | Saved |
|---|---|---|---|
| Corpus in the image, not a database | app + Postgres machine, 10 GB volume, snapshots | one stateless app machine | ~$3.97/mo |
| Scale to zero | `min_machines_running = 1` | `0`, with `auto_stop_machines = "suspend"` | app machine bills only while awake |
| Right-sized RAM | 1 GB, no JVM flags | 512 MB, `MaxRAMPercentage=45` | ~$1.9/mo |

At zero users this is now approximately **$0/month**; the app bills only for the seconds it is awake.

**The database went away because it was never doing database work.** Every `INSERT` in
`Database.kt` is on the seed path — at request time the corpus is strictly read-only, and it is
derived deterministically from the TSVs in `server/corpus`, which are in git. That is 3,807 rows and
~7.5 MB with embeddings, so an always-on Postgres machine and a 10 GB volume were being rented to
serve something the image can simply contain.

The BM25 migration also removes runtime query embeddings: `corpus-index.bin` now contains text
and opening keys only (about 1.6 MiB). ONNX and MiniLM are absent from the installed distribution;
optional comparison tools retain the former algorithm outside the production classpath.

**The 512 MB allocation is retained for now.** The earlier MiniLM build peaked at 304 MB RSS over
120 requests. The deployed BM25 build (release v42, 2026-11-28) measured 167 MiB RSS, with an
equal high-water mark, during a 100-request evaluation run, read from `/proc/<pid>/status` over
`fly ssh console`. That makes a smaller allocation a candidate, but this change leaves the VM size
and heap flags unchanged: `MaxRAMPercentage` and `[[vm]]` must move together, and one run is not
a sizing study.

If wake latency starts mattering, put `min_machines_running = 1` back. That is the one item here
that trades a product property for money; the other two are free.

### AI coach eval harness

The `:evals` module is a rule-based regression gate that scores every available generator against a
golden set. It has no judge model — v1 is rule-based only.

- **Golden set** — `evals/golden/candidates.json` holds 100 semantically distinct opening positions
  generated from the checked-in Lichess opening lines. Each case has `fen`, `bestMoveUci`, `tags`,
  and (for openings) `eco` + `expectedConcepts`. These are *candidates*: the repository owner must
  hand-check best-move and concept labels before treating the scorecard as article-grade evidence
  (see `evals/golden/README.md`).
- **Scorer** — move cases use the production `MoveCoachResponseValidator`; opening cases require all
  `expectedConcepts` to appear in the output (concept-coverage). Both check the 300-char length bound.
- **Fluency** — `FluencyScorer` adds a Flesch-Kincaid reading bound plus three string-checkable tone
  rules (process-praise-not-person-praise, criticism-carries-a-next-step, no "I see / I notice").
  The bound is **per surface and calibrated against that surface's own deterministic composer**
  (p90 + 1.0) rather than a single absolute target, and the grades are ordinal, not real US grade
  levels; see [fluency-calibration.md](docs/benchmarks/on-device-ai/fluency-calibration.md).
- **Routing** — `RouterEvalSuite` sweeps every policy across the Cartesian product of the runtime
  context axes and checks four named invariants (*never-reaches*, *always-reaches*, *carries*,
  *declares*), reported as a `route-selection` row. Its mutation test injects a deliberately-broken
  decider and asserts the sweep goes red, so the proof is itself proven. The scaffolding lives in
  `:evals`, never `:onDeviceAi` — that module is published and consumed by the React Native port.
- **Routes** — `:evals:run` executes every case against `FakeTextGenerator`, the deterministic
  fallback, `TemplateComposer` via a local in-process server instance, and (when
  `COACH_DEPLOYED_URL` is set and reachable) the deployed cloud service. It writes
  `evals/scorecard.md` with grounding-violation, reading-grade, fluency-violation, retry, fallback,
  and length-violation rates per route. The deployed row is grounded in the passages each response
  returned: an expected concept is required only when one of those passages supports it, and the
  row's note counts the concepts the live corpus did not support instead of scoring them as misses.
  On-device numbers (Cactus, Foundation Models) are collected manually on hardware and marked as
  such in the scorecard.
- **CI gate** — `.github/workflows/ai-coach-evals.yml` runs `:evals:run` on every PR touching
  `:onDeviceAi`, `:coachApi`, `:server`, `:evals`, or the opening-explainer app code. A grounding
  violation in any automated route fails the build. **Grounding is currently the only gating
  column** — reading grade, fluency and route-selection are scored and reported but do not yet fail
  the build.

```bash
./gradlew :evals:run          # regenerate evals/scorecard.md; fails on grounding regression
COACH_DEPLOYED_URL=https://… ./gradlew :evals:run   # also score the live deployment
EVAL_CALIBRATION=1 ./gradlew :evals:run             # print per-route reading-grade distributions
```

## Licence

The app is free software under the **GNU General Public License, version 3 or later** —
[COPYING.md](COPYING.md) states the terms and lists the third-party files that keep their own
licences (Stockfish, the piece artwork, the openings and rules corpora, the Gradle wrapper), and
[LICENSE](LICENSE) holds the full text. Store builds carry the same notice in-app under
**Settings → Open-source licences** (`LicensesScreen`), together with the GPL text and a link to this
repository, so every recipient of a binary gets the licence and a route to the source. Stockfish is
GPL software from its own authors and is shipped unmodified on Android; see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Benchmarking

To measure performance metrics of the on-device AI integration (init times, tokens/sec, memory), the project includes a dedicated benchmarking harness for both Android and iOS targets. 
- [On-Device Benchmark Harness](docs/benchmark-harness.md) — Execution instructions and architecture details for the harness.
- [Benchmark Schema](docs/benchmarks/on-device-ai/move-coach-benchmark-schema.md) — The schema and target latency thresholds for the metrics.

## Useful Gradle tasks

- `./gradlew :chess-core:check` runs the chess-core test suite across all targets (desktop + iOS sim + JS)
- `./gradlew :chess-core:jsNodeTest` runs just the Kotlin/JS tests (the target the React Native port consumes)
- `./gradlew test` runs shared unit tests
- `./gradlew :androidApp:assembleDebug :androidApp:installDebug` builds and installs the Android app
- `./gradlew :app:run` launches the desktop app
- `./gradlew :app:wasmJsBrowserDevelopmentRun` starts the web target
- `./gradlew :app:wasmJsBrowserDevelopmentRun` then open the page with **`?coach=1`** appended to the URL to enable the on-device Move Coach (Chrome/Edge only — requires WebGPU; loads `gemma-4-E2B-it-web.litertlm` ~2 GB from Hugging Face). Without `?coach=1` nothing is downloaded and the coach shows its rule-based line.
- `./gradlew :app:wasmJsBrowserDevelopmentRun` # run web target
- `./gradlew :app:wasmJsBrowserDevelopmentWebpack` # build web dev bundle without dev server
- `./gradlew :app:connectedAndroidDeviceTest` # Android UI tests (needs device/emulator)
- `./gradlew :app:iosSimulatorArm64Test` runs iOS Compose UI tests
- `./gradlew :app:desktopTest --tests "*board3d*"` runs the 3D desktop tests (DesktopRendererSmokeTest writes `build/chess3d-*.png` to eyeball the render)
- `./gradlew :chess-core:publishToMavenLocal` publishes `io.github.ber4444:chess-core` to the local Maven cache (for local cross-repo iteration)
- `./gradlew :coachApi:build` builds and tests the serialization-only wire-model module
- `./gradlew :coachApi:publishToMavenLocal :onDeviceAi:publishToMavenLocal` publishes both AI artifacts to the local Maven cache (for local cross-repo iteration with the RN port)
- `./gradlew :server:test` runs the cloud-AI service tests — opening explainer + position chat (Testcontainers Postgres; skips without Docker)
- `./gradlew :server:buildCorpusIndex` packages text and opening keys into the baked index without a model (the Docker build runs it for you)
- `./gradlew :server:seed` seeds the same corpus into Postgres for the reference implementation and its tests (needs `DATABASE_URL` + embedding model paths)
- `./gradlew :evals:run` runs the rule-based eval harness and regenerates `evals/scorecard.md` (fails on grounding regression; includes the `local-template-chat` route: 200 scored turns, 100 cases × 2 turns, 0% grounding-drift violations)
- `./gradlew :chess-core:desktopTest --tests "*Perft*"` runs the [perft gate](docs/perft.md) (canonical counts + Stockfish cross-check)
- `./gradlew :chess-core:desktopTest --tests "*PerftDeepTest*" -Dperft.deep=true` runs the deep perft tier (nightly-only depths; slow)
- `./gradlew :perft-mcp:test :perft-mcp:installDist` builds the [perft MCP server](docs/perft.md#the-mcp-server-perft-mcp)
- `tools/ios_3d_screenshot.sh` captures the real iOS 3D board from a booted simulator

### Publishing `chess-core`

The core is published to GitHub Packages from CI (`.github/workflows/publish-chess-core.yml`), driven
by a tag. To publish a new version:

```bash
git tag -a chess-core-v0.2.0 -m "Publish io.github.ber4444:chess-core:0.2.0"
git push origin chess-core-v0.2.0
```

The version is the tag with the `chess-core-v` prefix stripped. Consumers (the RN port, or any other
Kotlin project) add the GitHub Packages Maven repo (auth: PAT with `read:packages`) and depend on
`io.github.ber4444:chess-core:<version>`.

### Publishing the Three.js renderer

The reusable renderer is published as the npm package `@ber4444/chess-three-renderer` to GitHub
Packages. Bump `version` in `threejs-renderer/package.json`, then push a
`chess-three-renderer-v<version>` tag (for example `chess-three-renderer-v0.2.0`) or run
`.github/workflows/publish-chess-three-renderer.yml` manually with that version. Consumers
configure the `@ber4444` scope for `https://npm.pkg.github.com` and authenticate with a token that
has `read:packages` (the RN repository uses its existing `CHESS_PACKAGES_TOKEN` secret).
`cd threejs-renderer && npm ci && npm test && npm run test:browser` runs the package's tests; the
second needs a local Chrome. See `docs/threejs-renderer.md` for the host contract.

### Publishing `onDeviceAi` & `coachApi`

Both artifacts publish together from one tag (`:onDeviceAi` depends on `:coachApi` for wire models),
via `publish-on-device-ai.yml`:

```bash
git tag -a on-device-ai-v0.1.0 -m "Publish io.github.ber4444:onDeviceAi:0.1.0 + coachApi"
git push origin on-device-ai-v0.1.0
```

- articles on the app: https://medium.com/@gabor.berenyi.california
- app on google play: https://play.google.com/store/apps/details?id=io.github.ber4444.chess
- [RevenueCat Shipaton 2026 entry](https://devpost.com/software/ai-chess-coach-3d)

## Plan inventory

| Plan | Status |
|---|---|
| [Hybrid inference vendor adoption](docs/plans/hybrid-inference-vendor-adoption-plan.md) | Platform runtimes and route badges are in place. VA-8 article updates follow device measurements. |
| [Coaching grounded in verified game facts](docs/plans/on-device-coach-rag-unification.md) | RAG-1–3 landed. RAG-4 has a local Hint button, with assessment-backed chat and counterfactuals still open. Habit aggregation is in [PR #136](https://github.com/ber4444/compose-multiplatform-chess/pull/136). RAG-6 offline chat is optional. |
| [On-device AI next steps](docs/plans/on-device-ai-next-steps.md) | The summary validator, device scorer, and Rules Q&A benchmark harness are available. Rules Q&A has been measured on a Pixel 10 Pro XL; Game Summary physical-device runs are pending. |

## TODO

| # | Work | Status / next step |
|---|---|---|
| 5 | Position Chat Stop mid-stream | Verified on the Android emulator with a controlled SSE server on November 6, 2026. Stop removed the partial reply and closed the connection before the next chunk. Retry completed the same turn once. |
| 7 | [Repeat the 50-game Summary run](docs/plans/on-device-ai-next-steps.md#task-2--measure-game-summary-with-the-validator) | Requires an AICore phone and an Apple Intelligence iPhone. Any future rollout also depends on bringing Game Summary back as an app surface. Gates are zero invented tags, at least 90% validator acceptance, and p95 under 45 s. |
| 8 | [Benchmark Rules Q&A](docs/plans/on-device-ai-next-steps.md#task-3--benchmark-rules-qa) | Done on a Pixel 10 Pro XL ([results](docs/benchmarks/on-device-ai/rules-qa-2026-11.md)): correct rule cited 31/34, one factually wrong answer left (down from four), 4.2 s median. iOS measured on a simulator only. |
| 9 | [Score Game Summary device runs](docs/plans/on-device-ai-next-steps.md#score-game-summary-runs) | Both runners write assessed plies and the original model output. `:evals:scoreDeviceRun -Psurface=summary` replays the validator and checks the device verdict. Verified the JSONL round trip on all 50 emulator fixtures. |
