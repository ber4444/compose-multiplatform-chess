# Evaluation Suite Architecture (4 Layers)

The chess app's evaluation suite is organized into four layers tailored to how the product actually works: deterministic chess rules and engine assessments, retrieval- and fact-grounded AI orchestration, real-device runtime/rendering performance, and product coaching quality against deterministic baselines.

## Overview

| Layer | Purpose | Key Modules & Suites | Gate Policy |
|---|---|---|---|
| **L1: Engine & Non-LLM ML** | Chess rules, Stockfish assessment accuracy, Maia-3 parity | `:chess-core`, `:perft-mcp`, `:app` (`MaiaEncoderTest`, `MaiaOnDeviceTest`) | Required (`android-tests.yml` + nightly `PerftDeepTest`) |
| **L2: Routing, Retrieval & Grounding** | Policy/privacy invariants, BM25/book retrieval, prompt/validator grounding, diagnostics | `:evals`, `:ondeviceai`, `:server` | Required (`ai-coach-evals.yml` + `:evals:run`) |
| **L3: On-Device & System Perf** | Startup/3D idle power, TTFT/complete latency, memory, thermal/foreground limits, server spend | `:macrobenchmark`, `bench/` (`BenchProbe`), `:server` (`SpendLedger` tests) | Manual physical-device benches + `:server:test` spend gates |
| **L4: Product & Coaching Quality** | Readability/tone, semantic hallucination audits, blind preference vs. deterministic baseline, user-perceived latency & typed fallbacks | `:evals` (`FluencyScorer`, `scoreDeviceRun`), human review | Scored in `:evals:run`; human audit gates attaching any LLM |

---

## Layer 1 — Engine & Non-LLM ML

* **Legal move generation:** Verified arithmetically by the perft rig (`PerftTest`, `PerftCanonicalGateTest`, `PerftDeepTest`, `PerftVsStockfishTest` in `:chess-core`; see [perft.md](perft.md)).
* **Per-move assessments & habits:** `MoveAssessor`, `MotifDetector`, `DeterministicCoach`, and `HabitAggregator` ground Move Coach and History habits. Side-aware golden assessments live in `evals/golden/move-coach-facts-2026-11.json` (see [evals/golden/README.md](../evals/golden/README.md)).
* **Maia-3 human-move prediction:** Evaluated by distributional parity against PyTorch (`MaiaEncoderTest`, `MaiaOnDeviceTest`, `BundledMaiaParity.INT8_SHARE_TOLERANCE = 0.02`, logit diff `< 1e-3`) and rating-band calibration rather than Stockfish centipawn loss, because Maia is meant to model human moves at a target rating band rather than engine-optimal play.

## Layer 2 — Routing, Retrieval & Grounding Gates

* **Routing invariants:** `RouterEvalSuite` (`evals/src/main/kotlin/com/example/evals/RouterEval.kt`) sweeps 722 `(policy, context)` combinations plus mutation tests (`RouterEvalTest`), asserting `LOCAL_ONLY` privacy and `allowLocal = false` cloud constraints.
* **Retrieval precision:** `book-retrieval` in `:evals:run` verifies exact ECO resolution across the 100 golden cases via `InMemoryPassageRepository`, alongside `OnBoardRetrievalTest`, `LexicalRetrievalTest`, `InMemoryRetrievalGroundingTest`, and `BundledRuleLookupTool` tests.
* **Response grounding & diagnostics:** `MoveCoachResponseValidator`, `OpeningExplanationValidator`, `RulesQaResponseValidator`, `EvalScorer.scoreOpeningAgainstReturnedPassages`, multi-turn chat no-drift checks, and `CloudDiagnostics` checks (`Diag retrieval`, `Diag terminal`, `Diag corpus`).
* **Device validator parity:** `./gradlew :evals:scoreDeviceRun -Pfile=...` (`DeviceRunScorer`, `RulesQaDeviceRunScorer`, `SummaryDeviceRunScorer`) replays recorded facts through the production validators and reports any `disagreements` with on-device verdicts.

## Layer 3 — On-Device & System Performance

* **App startup & 3D idle power:** `:macrobenchmark` (`StartupBenchmark`, `IdlePowerBenchmark`, `BaselineProfileGenerator`) with Perfetto (`tools/fetch_perfetto.sh`) and `chessStartupTrace`, plus iOS `CADisplayLink` / Instruments measurements.
* **On-device LLM & Maia runtime profiling:** `BenchProbe` via `AndroidBenchRunner` (`bench/run_android.sh`) and `IosBenchRunner` (`iosAppUITests` + Xcode Instruments), reporting init p50, TTFT p50/p95, complete p50/p95, peak memory, thermal spikes, and `ErrorCode 30` background blocks in `DeviceRunScorer`.
* **Cloud service spend & footprint:** `:server:test` checks `ProviderCostBudget`, `SpendLedger`, and `stream_options.include_usage` settlement (`ChatUsageSettlementTest`), alongside `:server:verifyModelFreeRuntime`.

## Layer 4 — Product & Coaching Quality

* **Deterministic floor:** `DeterministicCoach`, `RulesQaGrounding`, `TemplateComposer`, and `TemplateChatComposer` ship zero-latency, zero-hallucination baselines. Any LLM candidate must beat the deterministic floor on usefulness/preference without failing grounding.
* **Readability & tone:** `FluencyScorer` scores Flesch-Kincaid grade bounds calibrated per surface (`MOVE_COACH`, `OPENING`, `CHAT`; see [fluency-calibration.md](benchmarks/on-device-ai/fluency-calibration.md)) plus process-praise, constructive-criticism, and no-self-reference rules.
* **Semantic hallucination & blind preference audits:** Automated validators do not catch every factual error (e.g., motif-to-`betterMoveDisplay` attribution edge cases, Rules Q&A factual accuracy beyond `[id]` provenance, or unvalidated `GameSummary` prose). Before attaching an LLM on any platform, run a hand-audited 100-case golden check and blind pairwise preference comparison against the deterministic baseline.
* **User-perceived latency & typed fallbacks:** Track end-to-end latency (engine idle analysis + route + TTFT/completion) alongside typed `ComposeAttempt` / `FallbackPresentation` outcomes (`Silent`, `Labeled`, `Retryable`, `budget_exhausted`) rather than bare fallback percentages.

---

## Excluded Benchmarks & Screening Policy

* **Excluded from the suite:**
  * `TinyMMLU` and `AA-Omniscience` — measure closed-book encyclopedic recall, whereas this app's text surfaces must stay strictly anchored to supplied Stockfish facts or BM25 passages.
  * Closed-book `ChessQA` — risks rewarding parametric memorization over retrieved corpus grounding.
  * `MLPerf Mobile` — measures standardized generic workloads rather than our custom `maia3-5m-int8.tflite` CPU runtime, Filament 3D path, or vendor text APIs.
* **Pre-integration triage only:** Short-form `IFBench` and minimal tool-calling checks (`BFCL`) may be used offline when screening a candidate base model prior to implementing `OnDeviceTextGenerator`, but are not maintained as CI gates.

## Commands

```bash
# Layer 1
./gradlew :chess-core:check
./gradlew :chess-core:desktopTest --tests "*Perft*"

# Layer 2 (+ Layer 4 automated scoring & scorecard generation)
./gradlew :evals:test :evals:run :ondeviceai:check
./gradlew :server:test :server:verifyModelFreeRuntime

# Layer 3 (physical devices)
./gradlew :macrobenchmark:connectedBenchmarkReleaseAndroidTest
./bench/run_android.sh
./gradlew :evals:scoreDeviceRun -Pfile=../build/bench/results.jsonl
```
