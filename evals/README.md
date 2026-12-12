# AI coach evals

`:evals` scores every available text generator against a golden set, with rules, not a judge model.
[evaluation-layers.md](../docs/evaluation-layers.md) places it among the project's other checks, and
[`scorecard.md`](scorecard.md) is its latest output.

- **Golden set.** [`golden/candidates.json`](golden/candidates.json) holds 100 distinct opening
  positions generated from the checked-in Lichess opening lines. Each case has a `fen`, a
  `bestMoveUci` and `tags`, and opening cases add an `eco` and `expectedConcepts`. The labels are
  still candidates until they are reviewed
  ([#234](https://github.com/ber4444/compose-multiplatform-chess/issues/234)); see
  [golden/README.md](golden/README.md).
- **Scoring.** Move cases go through the production `MoveCoachResponseValidator`. Opening cases must
  mention every expected concept. Both are held to the 300-character bound.
- **Fluency.** `FluencyScorer` adds a Flesch-Kincaid bound and three tone rules: praise the process,
  not the person; criticism carries a next step; no "I see" or "I notice". Each surface's bound is
  calibrated against its own deterministic composer (p90 + 1.0), and the grades are ordinal, not real
  US grade levels. See
  [fluency-calibration.md](../docs/benchmarks/on-device-ai/fluency-calibration.md).
- **Routing.** `RouterEvalSuite` sweeps every policy across the product of the runtime context axes
  and checks four invariants (*never-reaches*, *always-reaches*, *carries*, *declares*), reported as
  the `route-selection` row. A mutation test injects a broken decider and asserts that the sweep
  fails. The suite lives here, not in `:onDeviceAi`, because that module is published.
- **Routes.** `:evals:run` runs every case against `FakeTextGenerator`, the deterministic fallback,
  `TemplateComposer` and `TemplateChatComposer` on an in-process server, and the deployed service
  when `COACH_DEPLOYED_URL` is set and reachable. The deployed row is graded against the passages each
  response returned: a concept counts as missing only when one of those passages supports it.
  On-device rows (ML Kit/AICore, Foundation Models) come from device runs and are marked as such.
- **Device runs and audits.** `:evals:scoreDeviceRun` replays a bench run's recorded facts through
  the production validators. `:evals:exportAuditPack` and `:evals:scoreAudit` run the blind pairwise
  review that gates attaching any model. Both are described in
  [evaluation-layers.md](../docs/evaluation-layers.md).

[`ai-coach-evals.yml`](../.github/workflows/ai-coach-evals.yml) runs `:evals:test` and `:evals:run`
on pull requests that touch the AI modules, the server, the evals or the app's opening and chat code.
The run fails on any grounding or retrieval-diagnostic violation in an automated route, and on any
routing-invariant violation. Reading grade and fluency are scored and reported but don't fail it:
they are Layer 4 measures, judged in the blind audit.

```bash
./gradlew :evals:run                                 # regenerate scorecard.md; fails on a regression
COACH_DEPLOYED_URL=https://… ./gradlew :evals:run    # also score the live deployment
EVAL_CALIBRATION=1 ./gradlew :evals:run              # print per-route reading-grade distributions
```

[docs/litert-faithfulness-bypass.md](docs/litert-faithfulness-bypass.md) is the historical record of
the desktop LiteRT-LM faithfulness eval, removed in 2026-11 with the desktop coach.
