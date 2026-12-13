# Architecture

How the app is put together: the modules, the 3D rendering pipeline, the engines, and the gameplay
features. AI features have their own page, [ai-features.md](ai-features.md), and the cloud service has
[server/README.md](../server/README.md).

## Modules

- **`:chess-core`**: the Compose-free, platform-agnostic chess core: all game rules,
  FEN/UCI/SAN/PGN converters, `GameViewModel`, and the pure-Kotlin 3D-board math and scene mapping.
  It has no Compose, no russhwolf/Settings and no `java.lang.Process`. Targets: Android, JVM
  (desktop), iOS (arm64 and simulator), JS (IR) and Wasm. It is published to GitHub Packages as
  `io.github.ber4444:chess-core` ([`publish-chess-core.yml`](../.github/workflows/publish-chess-core.yml)),
  and both `:app` and the
  [React Native port](https://github.com/ber4444/react-native-kotlin-multiplatform-chess) consume it,
  so no Kotlin is duplicated across the two repos. It also holds the [perft rig](perft.md).
- **`:app`**: the Compose Multiplatform app: every screen, the platform glue, the Stockfish bridges,
  Maia-3 and the 3D renderers. It depends on `:chess-core` through `api(project(":chess-core"))`.
- **`:androidApp`**: the thin Android application wrapper (manifest, launcher icons) around `:app`.
- **`:onDeviceAi`**: AI orchestration in `commonMain`: route policies, prompt builders, validators and
  deterministic fallbacks for the Move Coach, Rules Q&A and the Opening Explainer. The platform
  runtimes are injected by the app (see [ai-features.md](ai-features.md#on-device-runtimes)).
  Published as `io.github.ber4444:onDeviceAi`, together with `:coachApi`
  ([`publish-on-device-ai.yml`](../.github/workflows/publish-on-device-ai.yml)), and consumed by `:app`
  and the React Native port.
- **`:coachApi`**: serialization-only wire models (`OpeningExplainRequest`/`Response` and the rest)
  shared by `:onDeviceAi` and the server. It is published because `:onDeviceAi` exposes its types in
  public signatures.
- **`:server`**: the Ktor cloud-AI service behind the Opening Explainer and Position Chat. See
  [server/README.md](../server/README.md).
- **`:evals`**: the AI eval harness: rule-based scoring against the golden set, the routing sweep,
  the device-run scorers and the blind audit. See [evals/README.md](../evals/README.md) and
  [evaluation-layers.md](evaluation-layers.md).
- **`:perft-mcp`**: a stdio [MCP server](perft.md#the-mcp-server-perft-mcp) that exposes the perft rig
  as three tools (`run_perft_gate`, `stockfish_divide`, `read_divergence`). It is JVM-only and shells
  out to Gradle and Stockfish.
- **`:macrobenchmark`**: Android startup and 3D idle-power benchmarks, and baseline-profile
  generation.
- **`threejs-renderer/`** (npm, not Gradle): the `@ber4444/chess-three-renderer` package, the web
  build's alternative 3D renderer and the React Native port's renderer. See
  [threejs-renderer.md](threejs-renderer.md).

Three seams keep the core and the app apart; don't re-couple them:

- `Piece` has no `asset` field. `:app` resolves drawables through the `Piece.asset()` extension in
  `PieceAssets.kt`.
- Core types carry no `@Immutable`. `:app`'s compiler infers stability again.
- `GameViewModel` takes a `GameSnapshotSink` (a core interface), not the russhwolf `CurrentGameStore`.
  `:app` adapts it with `CurrentGameStore.asSnapshotSink()`.

Each published module documents its public API in KDoc, in source.

## 3D rendering pipeline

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
        Renderer --> Web["Web (Wasm), default<br>FilamentWasmChessRenderer<br>(Filament / WebGL)"]
        Renderer --> WebThree["Web (Wasm), in Settings<br>ThreeJsChessRenderer<br>(Three.js / WebGL)"]
    end

    classDef common fill:#e3f2fd,stroke:#1e88e5,stroke-width:2px,color:#000;
    classDef state fill:#ffffff,stroke:#1e88e5,stroke-width:1px,color:#000;
    classDef contract fill:#fff8e1,stroke:#ffb300,stroke-width:2px,color:#000;
    classDef platform fill:#fafafa,stroke:#9e9e9e,stroke-width:2px,color:#000;

    class commonMain common;
    class GS,GameScreen,FC,FEN,BM,B3S,Assets state;
    class Renderer contract;
    class Android,iOS,Desktop,Web,WebThree platform;
```

The 3D board is playable: a shared camera, tap-to-move, ray picking and move animation. Desktop,
iOS and the web's Filament renderer share `FilamentEncodedChessRenderer` for the FEN-to-scene mapping,
camera, selection and transitions; each platform peer owns only its Filament surface.

- **Android**: Filament through SceneView, the visual reference.
- **iOS**: Metal-native Filament through a Swift/Obj-C++ `CAMetalLayer` bridge.
- **Desktop**: native C++ Filament with a headless swap chain and RGBA readback into Compose.
- **Web**: Filament (Wasm) by default, loading the same `chess.glb` as Android. **Settings → Web 3D
  renderer** switches to Three.js. In desktop Chrome, Filament used less JS heap (about 35 MB against
  77 MB) and showed the board sooner; both ran near 60 fps.

## Engines

- **Stockfish**:
  - Android ships Stockfish 17, because the Stockfish 18 binary exceeds GitHub's 100 MB file limit.
  - Desktop uses the system-installed binary (see Setup in the [README](../README.md#setup)).
  - Web runs `stockfish-18-lite-single.js` in a Web Worker.
  - iOS wraps `ChessKitEngine` through an async-to-sync bridge, with NNUE through `EvalFileSmall`.
  
  UCI is a stateful, single-conversation protocol, so `BaseStockfishEngine` serializes every
  exchange behind a `Mutex`. Overlapping callers (the move, the evaluation, the draw-offer check and
  the hint) cannot interleave `go`/`bestmove` lines and read each other's replies. See
  [Stockfish.md](Stockfish.md).
- **Maia-3**: a neural network trained to play like a human at a given rating. It is the default
  opponent wherever its model loads, and powers the History screen's human-move explorer. Android and
  iOS bundle the int8 LiteRT model, web downloads it from Hugging Face, and desktop runs the ONNX
  export. See [maia3-model-provenance.md](maia3-model-provenance.md) and
  [tools/maia3/README.md](../tools/maia3/README.md).
- **Perft**: the move generator is checked against arithmetic ground truth:
  [canonical perft counts](https://www.chessprogramming.org/Perft_Results) for six standard positions,
  and a `go perft` divide-diff against Stockfish over a seeded random walk of midgame and endgame
  positions. It runs in CI on every PR, and a deeper tier runs nightly. See [perft.md](perft.md).

## Gameplay and persistence

- **Rules**: every standard chess rule, plus draw by agreement. Stockfish offers a draw when it
  judges the position drawish, and you accept or decline.
- **Opponent**: Maia-3 ("plays like a person at your level") or Stockfish, chosen in Settings. The
  difficulty setting (Easy, Medium, Hard, Max) maps to a Maia rating band, or to Stockfish's UCI
  `Skill Level` and a per-move think time.
- **Game lifecycle**: the game in progress is saved after every move and restored at the next launch.
  At the end of a game you can **Save game** to History and **Share PGN** (share sheet, file dialog or
  download). The PGN uses full SAN with the Seven Tag Roster, so lichess.org's "Import game" accepts
  it. **History** lists saved games, each with a detail view and delete.
- **Per-move assessment**: every ply stores what it cost the player. A centipawn is a hundredth of a
  pawn, so a 50-centipawn loss threw away about half a pawn of advantage. Each `MoveRecord` carries a
  `MoveAssessment` (`cpBefore`, `cpPlayed`, `cpBest`, `cpLoss`, a `MoveClass` from BEST to BLUNDER,
  and the detected `motifs`), computed by `MoveAssessor` and `MotifDetector` in `:chess-core`.
  `GameHistoryBackfiller` assesses games saved before the feature existed. The class thresholds (10,
  30, 60, 100 and 300 centipawns) are calibrated to Stockfish's scale, so changing engines
  invalidates stored assessments, and without an engine there are no assessments at all.
- **Hint**: asks the engine for the best move and shows it in SAN ("Hint: Try Nf3"), with no model
  and no network. The button is hidden when no engine is attached, because the CPU fallback plays a
  random capture-preferring move. A hint always searches at `EngineDifficulty.HARD`, so on Easy it
  doesn't teach a deliberately weakened move.
- **Cross-game habits**: the top of **History** groups the player's mistakes and blunders across
  recent saved games by recurring motif. A habit has to repeat across several games, not within one
  bad game. Each habit links to practice positions (`fenBefore` and the engine's better move) with
  deterministic narration (`HabitNarrator`). No model or network is involved.
- **Human-move explorer**: in a saved game's detail view, Maia-3 shows what players at a chosen
  rating band play in each position.
- **Screens and settings**: `AppRoot` switches between the game, **History**, **Settings**,
  **Rules** and **Chat**. Settings holds:
  - the opponent (when Maia-3 is available);
  - the difficulty;
  - the player side (play Black and the engine opens);
  - **Use AI features**, which turns off every AI surface at once;
  - **Enable AI Move Coach**;
  - the 3D board;
  - the web 3D renderer (web only);
  - **Open-source licences**.
