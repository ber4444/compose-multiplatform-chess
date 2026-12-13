# Compose Multiplatform chess app with a 3D view mode and AI coaching

Live on [Google Play](https://play.google.com/store/apps/details?id=io.github.ber4444.chess)
and [Apple TestFlight](https://testflight.apple.com/join/sXp1vXd5), or play in a desktop browser at
[compose-chess-web.fly.dev](https://compose-chess-web.fly.dev). The web build leaves out the two
cloud features, the Opening Explainer and Position Chat; on a phone or tablet the page shows only the
store links.

- One Compose Multiplatform codebase for Android, iOS, desktop and the web (Wasm).
- A playable 3D board, rendered with Filament on every platform, plus Three.js as an option on the
  web.
- Two opponents: Maia-3, which plays like a person at your rating, and Stockfish.
- Every move is assessed by the engine. Saved games carry those assessments, cross-game habits, and
  a human-move explorer.
- AI coaching: a per-move coach, rules questions, opening explanations and position chat. Each
  feature runs on the device or goes to the cloud according to an enforced policy, and a model's
  answer reaches the screen only if a validator accepts it. It is all free, with no purchases.
- Optional online play and cloud saves, each behind a build switch that is off by default:
  `CHESS_ENABLE_MULTIPLAYER=1` shows **Play Online**, which talks to Lichess directly for casual 15+10
  challenges and the signed-in account's archive, with AI, hints and engine analysis kept to solo
  play. `CHESS_ENABLE_SOLO_HISTORY_SYNC=1` and `CHESS_ENABLE_SOLO_RESUME_SYNC=1` sync solo history and
  the game in progress through Firebase Authentication and Firestore, behind the same Fly.io
  service.

## Setup

JDK 21 is the only JDK the project needs; Gradle provisions it through the foojay resolver if it is
missing.

- **Desktop**: run `tools/fetch_filament_desktop.sh` once after cloning, and install Stockfish
  (`brew install stockfish`, `sudo apt install stockfish`, `sudo pacman -S stockfish` or
  `sudo dnf install stockfish`).
- **iOS** needs macOS and Xcode 26 or later: run `tools/fetch_filament_ios.sh`, open
  `iosApp/iosApp.xcodeproj`, and run the `iosApp` scheme. Stockfish comes bundled.

```bash
./gradlew :androidApp:installDebug            # Android
./gradlew :app:run                            # desktop
./gradlew :app:wasmJsBrowserDevelopmentRun    # web; ?coach=1 tries the WebGPU coach (about a 2 GB download)
./gradlew test                                # shared unit tests
```

[CLAUDE.md](CLAUDE.md#commands) lists every other build, test and tooling command, and what CI runs.

## Modules

| Module | What it is |
|---|---|
| `:chess-core` | Rules, notation and `GameViewModel`, with no Compose. Published, and shared with the [React Native port](https://github.com/ber4444/react-native-kotlin-multiplatform-chess) |
| `:app` | The Compose Multiplatform app: screens, platform glue, engines and 3D renderers |
| `:androidApp` | The Android application wrapper |
| `:onDeviceAi`, `:coachApi` | AI route policies, prompts, validators and fallbacks, and their wire models. Published |
| `:server` | The cloud coach service, and the optional cloud-save API ([server/README.md](server/README.md)) |
| `:saveapi` | Wire models for the cloud-save API, shared by `:app` and `:server` |
| `:evals` | The AI eval harness ([evals/README.md](evals/README.md)) |
| `:perft-mcp` | An MCP server for the perft rig |
| `:macrobenchmark` | Android startup and idle-power benchmarks |
| `threejs-renderer/` | The `@ber4444/chess-three-renderer` npm package |

## Documentation

- **How it works**: [architecture](docs/architecture.md), [AI features](docs/ai-features.md),
  [on-device AI architecture](docs/on-device-ai-architecture.md), [Stockfish](docs/Stockfish.md),
  [Three.js renderer](docs/threejs-renderer.md), [Maia-3 model provenance](docs/maia3-model-provenance.md)
  and its [conversion tools](tools/maia3/README.md),
  [rules corpus](onDeviceAi/src/commonMain/resources/rulesCorpus/README.md).
- **Testing and evaluation**: [evaluation layers](docs/evaluation-layers.md),
  [perft rig](docs/perft.md), [AI coach evals](evals/README.md) and their
  [scorecard](evals/scorecard.md), [golden set](evals/golden/README.md),
  [on-device benchmark harness](docs/benchmark-harness.md) and its
  [metrics schema](docs/benchmarks/on-device-ai/move-coach-benchmark-schema.md).
- **Measurements**: [on-device AI benchmarks](docs/benchmarks/on-device-ai/) and
  [server retrieval benchmarks](docs/benchmarks/server-retrieval/).
- **Releases and stores**: [weekly releases](docs/mobile-releases.md),
  [App Store listing](docs/store/app-store-listing.md),
  [Google Play listing](docs/store/google-play-listing.md).
- **Online play and cloud saves**: [staging setup and feature switches](server/firebase/README.md)
  and [release gates](docs/superpowers/plans/2026-11-06-lichess-multiplayer.md).
- **Plans**: [on-device AI next steps](docs/plans/on-device-ai-next-steps.md),
  [coaching grounded in game facts](docs/plans/on-device-coach-rag-unification.md),
  [hybrid inference vendor adoption](docs/plans/hybrid-inference-vendor-adoption-plan.md) and
  [its review fixes](docs/plans/review-fixes-hybrid-inference.md). Open work is tracked in
  [issues](https://github.com/ber4444/compose-multiplatform-chess/issues).

## Releases and publishing

| What | Workflow |
|---|---|
| iOS TestFlight | [`ios-testflight.yml`](.github/workflows/ios-testflight.yml) |
| Google Play internal testing | [`android-play-internal.yml`](.github/workflows/android-play-internal.yml) |
| macOS TestFlight | [`macos-testflight.yml`](.github/workflows/macos-testflight.yml) |
| Web build and privacy policy | [`web-release.yml`](.github/workflows/web-release.yml) |
| `io.github.ber4444:chess-core` (tag `chess-core-v<version>`) | [`publish-chess-core.yml`](.github/workflows/publish-chess-core.yml) |
| `io.github.ber4444:onDeviceAi` and `coachApi` (tag `on-device-ai-v<version>`) | [`publish-on-device-ai.yml`](.github/workflows/publish-on-device-ai.yml) |
| `@ber4444/chess-three-renderer` (tag `chess-three-renderer-v<version>`) | [`publish-chess-three-renderer.yml`](.github/workflows/publish-chess-three-renderer.yml) |

[Weekly releases](docs/mobile-releases.md) covers signing, secrets, schedules, and the Codemagic
workflows being retired.

## Licence

GPL-3.0-or-later. [COPYING.md](COPYING.md) states the terms and lists the files under other
licences, [LICENSE](LICENSE) holds the full text, and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
covers Stockfish and the other bundled dependencies. The apps show the same notice under
**Settings → Open-source licences**.

## Links

- [Articles about the app](https://medium.com/@gabor.berenyi.california)
- [RevenueCat Shipaton 2026 entry](https://devpost.com/software/ai-chess-coach-3d)
