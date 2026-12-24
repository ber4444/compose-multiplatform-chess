# Evaluation Suite Architecture (4 Layers)

The chess app's evaluation suite is organized into four layers tailored to how the product actually works: deterministic chess rules and engine assessments, retrieval- and fact-grounded AI orchestration, real-device runtime/rendering performance, and product coaching quality against deterministic baselines.

## Overview

| Layer | Purpose | Key Modules & Suites | Gate Policy |
|---|---|---|---|
| **L1: Engine & Non-LLM ML** | Chess rules, Stockfish assessment accuracy, Maia-3 parity with PyTorch per rating band | `:chess-core`, `:perft-mcp`, `:app` (`MaiaEncoderTest`, `MaiaOnDeviceTest`) | Required (`android-tests.yml` + nightly `PerftDeepTest`) |
| **L2: Routing, Retrieval & Grounding** | Policy/privacy invariants, BM25/book retrieval, prompt/validator grounding, diagnostics | `:evals`, `:ondeviceai`, `:server` | Required (`ai-coach-evals.yml` + `:evals:run`) |
| **L3: On-Device & System Perf** | Startup/3D idle power, TTFT/complete latency, memory, thermal/foreground limits, server spend | `:macrobenchmark`, `bench/` (`BenchProbe`), `:server` (`SpendLedger` tests) | Manual physical-device benches + `:server:test` spend gates |
| **L4: Product & Coaching Quality** | Readability/tone, semantic hallucination audits, blind preference vs. deterministic baseline, user-perceived latency & typed fallbacks | `:evals` (`FluencyScorer`, `scoreDeviceRun`, `exportAuditPack` / `scoreAudit`), Claude review | Scored in `:evals:run`; Claude's blind audit gates attaching any LLM |

---

## Layer 1 — Engine & Non-LLM ML

* **Legal move generation:** Verified arithmetically by the perft rig (`PerftTest`, `PerftCanonicalGateTest`, `PerftDeepTest`, `PerftVsStockfishTest` in `:chess-core`; see [perft.md](perft.md)).
* **Per-move assessments & habits:** `MoveAssessor`, `MotifDetector`, `DeterministicCoach`, and `HabitAggregator` ground Move Coach and History habits. Side-aware golden assessments live in `evals/golden/move-coach-facts-2026-12.json` (see [evals/golden/README.md](../evals/golden/README.md)).
* **Maia-3 human-move prediction:** Evaluated by distributional parity against PyTorch's top-5 moves at each golden rating band (`BundledMaiaParity`, run by `OnnxMaiaRuntimeTest`, `MaiaLiteRtSimulatorTest` and `MaiaOnDeviceTest`; encoder and band mapping in `MaiaEncoderTest`): the top move must match and every share must be within `FLOAT_SHARE_TOLERANCE = 1e-3` for float exports or `INT8_SHARE_TOLERANCE = 0.02` for the bundled int8 file. It is not scored by Stockfish centipawn loss, because Maia is meant to model human moves at a target rating band rather than engine-optimal play. There is no separate calibration test of predicted versus observed human move frequencies.

## Layer 2 — Routing, Retrieval & Grounding Gates

* **Routing invariants:** `RouterEvalSuite` (`evals/src/main/kotlin/com/example/evals/RouterEval.kt`) sweeps 722 `(policy, context)` combinations plus mutation tests (`RouterEvalTest`), asserting `LOCAL_ONLY` privacy and `allowLocal = false` cloud constraints.
* **Retrieval precision:** `book-retrieval` in `:evals:run` verifies exact ECO resolution across the 100 golden cases (all A00) via `InMemoryPassageRepository`, and `book-retrieval-families` does the same for 100 openings spread over all five ECO volumes, alongside `OnBoardRetrievalTest`, `LexicalRetrievalTest`, `InMemoryRetrievalGroundingTest`, and `BundledRuleLookupTool` tests.
* **Response grounding & diagnostics:** `MoveCoachResponseValidator` (including every named-diagonal and open-file claim), `OpeningExplanationValidator`, `RulesQaResponseValidator` (provenance plus `RulesQaFactCheck`, which refuses an answer that contradicts a cited passage on a number, a negated rule or a piece's movement), `EvalScorer.scoreOpeningAgainstReturnedPassages`, multi-turn chat no-drift checks, and `CloudDiagnostics` checks (`Diag retrieval`, `Diag terminal`, `Diag corpus`).
* **Device validator parity:** `./gradlew :evals:scoreDeviceRun -Pfile=...` (`DeviceRunScorer`, `RulesQaDeviceRunScorer`, `SummaryDeviceRunScorer`) replays recorded facts through the production validators and reports any `disagreements` with on-device verdicts; for Rules Q&A it also lists recorded answers today's contradiction check would refuse (`contradictions`).

## Layer 3 — On-Device & System Performance

* **App startup & 3D idle power:** `:macrobenchmark` (`StartupBenchmark`, `IdlePowerBenchmark`, `BaselineProfileGenerator`) with Perfetto (`tools/fetch_perfetto.sh`) and `chessStartupTrace`, plus iOS `CADisplayLink` / Instruments measurements.
* **On-device LLM & Maia runtime profiling:** `BenchProbe` via `AndroidBenchRunner` (`bench/run_android.sh`) and `IosBenchRunner` (`iosAppUITests` + Xcode Instruments), reporting init p50, TTFT p50/p95, complete p50/p95, routing p50/p95, peak memory, thermal spikes, and `ErrorCode 30` background blocks in `DeviceRunScorer`.
* **Chat streaming shape:** `:evals:run` writes `build/<route>-timings.txt` per chat route with TTFT, completion, token-event counts, inter-token gap p50/p95/max and bursts per turn (a gap of 100 ms or more starts a burst).
* **Cloud service spend & footprint:** `:server:test` checks `ProviderCostBudget`, `SpendLedger`, and `stream_options.include_usage` settlement (`ChatUsageSettlementTest`), alongside `:server:verifyModelFreeRuntime`.

## Layer 4 — Product & Coaching Quality

* **Deterministic floor:** `DeterministicCoach`, `RulesQaGrounding`, `TemplateComposer`, and `TemplateChatComposer` ship zero-latency, zero-hallucination baselines. Any LLM candidate must beat the deterministic floor on usefulness/preference without failing grounding.
* **Readability & tone:** `FluencyScorer` scores Flesch-Kincaid grade bounds calibrated per surface (`MOVE_COACH`, `OPENING`, `CHAT`; see [fluency-calibration.md](benchmarks/on-device-ai/fluency-calibration.md)) plus process-praise, constructive-criticism, and no-self-reference rules.
* **Semantic hallucination & blind preference audits:** Automated validators do not catch every factual error (e.g., motif attribution, Rules Q&A errors the conservative contradiction check does not cover, or unvalidated `GameSummary` prose). Before attaching an LLM on any platform, Claude reviews a blind pairwise comparison of at least 100 shown answers against the deterministic baseline. There is no hand audit: Claude's verdict is the gate. The reviewer must not be the model under test, and it signs every row with its model id, which `scoreAudit` prints and records:
  * `./gradlew :evals:exportAuditPack -Pfile=<run.jsonl> -Psurface=coach|summary|rules-qa|pairs` samples 100 answers the user would actually have seen (today's validator for coach rows; `Success` / `Model` rows for summary and Rules Q&A; `pairs` for files such as the `build/audit-input/local-llm-compose-pairs.jsonl` that `:evals:run` writes when the local LLM composer runs) and writes `audit-review.jsonl`, the sealed `audit-key.json` and `audit-rubric.md` under `build/audit/`. A and B are shuffled with a fixed seed (`-Pseed`).
  * Claude fills `preferred` (`A`, `B` or `tie`), `hallucinationA`/`hallucinationB`, `notes` and `reviewer` per line, reading only the sheet and `audit-rubric.md`: not the key, not the run's results file, not any LLM judge's output for the run.
  * No person checks Claude's flags. Scoring a second LLM judge on the same rows (for example ferryman's `judge_move_coach_run.py`) shows where two raters disagree; read those rows before trusting a verdict near the bar. In August 2026 hand checks upheld 1 of 12 of that judge's `mlkit-aicore-full` flags (the rest restated supplied facts) but 5 of 8 of its Foundation Models flags ([android-model-latency-2026-08.md](benchmarks/on-device-ai/android-model-latency-2026-08.md)).
  * `./gradlew :evals:scoreAudit` (reads those two files by default; `-Preview=… -Pkey=…` otherwise) unblinds the sheet and prints `PASS`, `FAIL` or `INCOMPLETE`. The ship bar: at least 100 reviewed rows, the model preferred on more than half of the decided (non-tie) rows, and a model hallucination rate no higher than the baseline's. It exits non-zero unless `PASS` (`-Pgate=false` to only print); `-Precord=true` appends the verdict and its reviewer to `audits/history.jsonl` so periodic audits leave a trail.
* **User-perceived latency & typed fallbacks:** `scoreDeviceRun` reports end-to-end latency per move: the on-device Stockfish assessment the bench runs for each case (the stand-in for `runIdleAnalysis`), plus routing (`BenchProbe.onRouteStart` / `onRouteDecided`), plus time to first text and to the complete answer. Model warmup is reported separately as init p50. Runs recorded before these columns existed, and pre-assessed fixture runs, show `n/a`. Fallbacks are reported as the `FallbackPresentation` state each recorded reason maps to in the app (`silent`, `labeled`, `retryable`, plus `budget_exhausted` for cloud spend refusals) rather than as a bare percentage.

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

# Layer 4 (Claude's blind audit before attaching any LLM)
./gradlew :evals:exportAuditPack -Pfile=../build/bench/results.jsonl -Psurface=coach
# Claude fills evals/build/audit/audit-review.jsonl from evals/build/audit/audit-rubric.md
./gradlew :evals:scoreAudit -Precord=true
```
