# AI features

Four AI features share one seam. `:onDeviceAi` owns the route policies, prompt builders, validators
and deterministic fallbacks; `:app` owns the UI and injects the platform runtime. The features differ
in where inference runs and in what leaves the device.

| Feature | Where it appears | Route and policy |
|---|---|---|
| **Move Coach** | The panel below the board, once your move is answered: the deterministic explanation of that ply's `MoveAssessment`, reworded by the phone's on-device model where it has one | On-device; `AiRoutePolicies.moveCoachOffline`: `LOCAL_ONLY`, 0¢ |
| **Rules Q&A** | The **Rules** screen | On-device retrieval and generation; `AiRoutePolicies.rulesQaOffline`: `LOCAL_ONLY`, 0¢ |
| **Opening Explainer** | The game-over window | Cloud; `AiRoutePolicies.openingExplainer`: `PUBLIC_OR_SYNTHETIC`, with a server cost cap of 1.5¢ by default |
| **Position Chat** | The **Chat** screen, any number of turns mid-game | Cloud SSE; `AiRoutePolicies.positionChat`: `PUBLIC_OR_SYNTHETIC`, with a server cost cap of 1.5¢ by default |

Everything is free: there are no purchases, subscriptions or paywall. The AI features are
experimental, and charging for them was not justified at their current quality.

Only the two cloud policies set `allowCloud = true`, and they carry public chess data only: the FEN,
the SAN move list and a bounded conversation history, with no user identifiers. The two on-device
policies are `LOCAL_ONLY` with a 0¢ budget, so `AiRoutePolicyDecider` can never hand them a cloud
route. The one other thing that leaves the device is the Move Coach's anonymous performance report
on iOS and Android, which carries no chess data at all (see [Per-surface details](#per-surface-details)).

## Availability per platform

| Feature | Android | iOS | Desktop | Web |
|---|---|---|---|---|
| **Move Coach** | Gemini Nano (ML Kit, the FULL model) where AICore has it or can download it; deterministic elsewhere, including on every emulator | Foundation Models on iOS 26+ devices with Apple Intelligence on; deterministic elsewhere | Deterministic | Deterministic by default; add `?coach=1` in a browser with WebGPU to run LiteRT-LM |
| **Rules Q&A** | Rulebook retrieval, plus ML Kit generation when the availability probe finds an eligible AICore model | Foundation Models on iOS 26+ devices with Apple Intelligence on | Answers from the bundled rulebook, with no model (`RetrievalOnlyRulesQaAnswerer`) | Same as desktop |
| **Opening Explainer**, **Position Chat** | On, against the coach server's base URL baked in at build time (see [server/README.md](../server/README.md#app-side-wiring)) | Same as Android | Same as Android | Off: the web build hides both, because every request is a billed provider call |

**Settings → Use AI features** (`AppSettings.aiFeaturesEnabled`, on by default) is the one switch over
every AI surface. Off, it hides the Move Coach panel and its Explain button, removes the Opening
Explainer and Position Chat so nothing is sent to the coach server, and makes Rules Q&A answer from
the rulebook alone, so Android never calls ML Kit, iOS never calls Apple's model, and no performance
report is sent. It leaves the
opponent, Hint, the per-move assessments and History alone: those are the game and its analysis, and
they run on the device. **Enable AI Move Coach** (`AppSettings.aiCoachEnabled`, on by default) sits
under it and guards only the automatic per-move coach.

## On-device runtimes

The entry points inject the runtimes through the `OnDeviceTextGenerator` / `VendorRouteExecutor`
seam.

| Target | Runtime | Notes |
|---|---|---|
| Android | ML Kit/AICore (Gemini Nano), for Rules Q&A and the Move Coach | Rules Q&A's probe checks FAST and FULL. The Move Coach checks FULL only, the model its blind audit passed on, and downloads it through AICore where the device supports it; `ANDROID_MOVE_COACH_ROLLOUT` in `AndroidMoveCoachPolicy.kt` is the switch. See [gemini-nano-coach-audit-2026-12.md](benchmarks/on-device-ai/gemini-nano-coach-audit-2026-12.md) |
| iOS | Foundation Models, for the Move Coach through `FoundationMoveCoachBridge` (registered into `FoundationModelsBridgeRegistry` from `iOSApp.swift`) and for Rules Q&A through `FoundationRulesQABridge` | The system model. Every Foundation Models call is gated by `@available(iOS 26.0, *)`; the app itself deploys to iOS 16.0, the floor ChessKitEngine sets. The Move Coach attaches it in every build, the App Store included; `MOVE_COACH_MODEL_ROLLOUT` in `IosMoveCoachModel.kt` is the switch (`PRE_RELEASE` limits it to debug and TestFlight builds, `OFF` turns it off). See [foundation-models-coach-prompt-2026-12.md](benchmarks/on-device-ai/foundation-models-coach-prompt-2026-12.md) |
| Desktop | None | Qwen3-0.6B through LiteRT-LM shipped behind `CHESS_ENABLE_COACH=1` until 2026-11, and was removed after losing to the deterministic coach on the golden set. See [desktop-qwen3-coach-2026-11.md](benchmarks/on-device-ai/desktop-qwen3-coach-2026-11.md) |
| Web (Wasm) | `@litert-lm/core` from the jsDelivr CDN, in a module Web Worker so inference stays off the main thread | `gemma-4-E2B-it-web.litertlm`, about 2 GB, only with `?coach=1`. Without WebGPU the generator reports itself unavailable and the coach falls back to `MoveCoachFallback`. See [desktop-wasm-litert-lm.md](benchmarks/on-device-ai/desktop-wasm-litert-lm.md) |
| JS (`js(IR)`) | `UnsupportedTextGenerator` | The React Native port has no WebGPU or workers |

The Android app ships no language model of its own; Gemini Nano belongs to Android. On a supported
phone that does not have it yet, the Move Coach asks AICore to download it, and so can a Rules Q&A
question. The Move Coach does this only while *Use AI features* and the coach are both on, and it
stops waiting if either is switched off. The earlier bundled-model route, Cactus, was removed:
every model in its catalog was benchmarked on a Galaxy Z Fold 3, and each one lost to the
deterministic text on latency, on truth, or both, with up to 36 s per answer and one fluent claim
that a knight on h3 "controls the center".
[android-model-latency-2026-08.md](benchmarks/on-device-ai/android-model-latency-2026-08.md) has
those numbers, the raw outputs, and why AICore can't be tested on an emulator.

## How routing is enforced

`AiRoutePolicyDecider.decide(policy, context)` in `commonMain` is the single routing authority, and
its decision carries the chosen runtime: `Decision.RunOnDevice(route: VendorRoute)`. No second step
can pick a route, so no platform code can reach a conclusion the policy doesn't allow. The platform
`actual`s have two narrow jobs, and never see an `AiRoutePolicy`:

- `probeAvailableLocalVendors()` reports what this device can run, as an ordered `List<VendorRoute>`
  on `AiContextSnapshot`.
- `VendorRouteExecutor.execute(route)` builds the one generator it is handed. It is an exhaustive
  `when` with no `else`, and it throws if it is ever given another platform's route.

Device capability is an argument, not an `expect val`, so every platform's routing is tested from
`commonTest`. `AiRoutePolicyDeciderTest` sweeps the vendor lists, network states, user settings and
thermal states, and pins the invariant that a `LOCAL_ONLY` policy never yields a route whose
`isCloudCapable` is true. `RouterEvalSuite` in `:evals` repeats the sweep as a CI gate (see
[evaluation-layers.md](evaluation-layers.md)).

## Per-surface details

- **Move Coach** explains your own move from the facts of its assessment: `cpLoss`, `MoveClass` and
  the motifs. Code detects, and the model only narrates. `GameViewModel` fires `onMoveCoached` after
  the engine's reply is applied, and skips it when that reply ends the game. `MoveCoachManager` runs a
  cancellable job that never blocks the move. The panel shows the deterministic line at once, and
  where a model is attached it rewrites the explanation only: the headline is always
  `DeterministicCoach`'s. The validator enforces a 300-character bound, forbidden phrases and
  grounding; a rejection keeps the deterministic line, with no retry. See
  [on-device-ai-architecture.md](on-device-ai-architecture.md).

  A model is attached on iOS (Foundation Models) and Android (Gemini Nano, FULL only), in store
  builds as well as debug ones, and only after a check finds the model ready. A phone without one
  gets no orchestrator, so it shows the deterministic line at once instead of a spinner on every
  move. Foreground and thermal state are read on every request, because AICore refuses to generate
  in the background and the decider has to fall back instead.

  Each request on those two platforms sends an anonymous performance report to the coach server
  (`POST /v1/telemetry/move-coach`, wire type `MoveCoachTelemetryReport` in `:coachApi`), plus one
  per launch saying whether the model was usable. A report describes the request's shape, never its
  content: the outcome, the fallback reason and validator rule as fixed slugs, step names, timings,
  token count, answer length, and the app version, OS version and phone model. It carries no
  identifier, position, move or text, and the server refuses a report with any value outside its
  fixed vocabularies and character sets (`MoveCoachTelemetryRules`). The iOS
  App Store and TestFlight builds and the Android Play Store install send reports. Debug builds send
  them only on request (`CHESS_COACH_TELEMETRY=1` on iOS, `--ez coach_telemetry true` on Android),
  and sideloaded or benchmark Android releases never do. The privacy policy declares the reports;
  [server/README.md](../server/README.md#monitoring-the-on-device-move-coach) shows how to read them.
- **Rules Q&A** keeps retrieval and generation on the device. The corpus is a bundled 30-passage
  FIDE/Wikibooks adaptation ([rulesCorpus](../onDeviceAi/src/commonMain/resources/rulesCorpus/README.md)),
  ranked with BM25 by `BundledRuleLookupTool`.
  [rules-qa-retrieval-decision.md](benchmarks/on-device-ai/rules-qa-retrieval-decision.md) explains
  why BM25 and not a bundled embedding model. iOS uses a native Foundation Models `Tool` with
  `NLEmbedding` ranking at query time. Android starts with BM25, then lets an available ML Kit model
  refine the lookup and phrase the answer. The retrieved passage is the answer whenever model output
  is unavailable or fails validation.
- **Opening Explainer** posts the FEN and the first 20 SAN plies to the server, which retrieves
  grounded passages and composes a 2–3 sentence explanation. The app waits up to 25 seconds and
  offers Retry on a timeout or failure.
- **Position Chat** is cloud-only by design: there is no on-device chat generator, and an on-device
  route decision counts as "no route". `KtorStreamingChatClient` streams with
  `preparePost{}.execute{}` and `bodyAsChannel()`. **Stop** cancels the request in flight, between
  chunks too. **Retry** re-sends the turn, and `ChatViewModel` holds a single `streamJob`, so at most
  one stream is live. A turn sends the last 6 turns and at most 20 SAN plies; the server caps history
  on its own and re-pins retrieval every turn. A slow first token is bounded twice: by `HttpTimeout`
  (10 s connect, 30 s socket, 60 s request) and by a 45 s `withTimeout` around the whole turn.

## Fallback states

A fallback is not one state. `AiRoutePolicyDecider.FallbackReason` is sealed and reaches the UI typed,
and `movecoach/FallbackPresentation` maps it to exactly three outcomes:

| Presentation | Reasons | What the user sees |
|---|---|---|
| `Silent` | no local model, offline, no route, backgrounded, validator veto, CRITICAL thermal | Ordinary coach text with no error chrome: the deterministic line is the product, not a failure message |
| `Labeled` | quota exhausted | A one-line note, because waiting changes the outcome |
| `Retryable` | timeout | The note plus a **Retry** button (`MoveCoachManager.retry()` replays the last request) |

An overheating device degrades to the deterministic coach and never shows an empty panel. That holds
because the orchestrator's fallback text is never blank, which `DefaultAiCoachOrchestratorTest` pins.
Adding a `FallbackReason` is a compile error in `FallbackPresentation.of` until it is given a state.
