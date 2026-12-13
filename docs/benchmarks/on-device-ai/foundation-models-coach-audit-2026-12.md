# iOS Move Coach: Foundation Models blind audit on the 2026-12 facts — 2026-12-12

The Layer 4 gate (`docs/evaluation-layers.md`) for attaching Apple's Foundation Models to the iOS
Move Coach, rerun on `evals/golden/move-coach-facts-2026-12.json`. That file carries the #222 motif
rules: pins and skewers only when the move created them, and no `hangs-piece` on moves graded GOOD
or better. The only earlier audit (`evals/audits/history.jsonl`, first line) replayed the 2026-11
facts, stopped at 50 reviewed rows, and three of its four model hallucinations were pins the facts
themselves had wrongly credited to the move.

**Verdict: FAIL.** The model is preferred on 35 of 63 decided pairs (55.6%), which clears the
preference half of the bar. It is flagged for 8 hallucinations against 0 for `DeterministicCoach`,
which fails the other half. Foundation Models stays unattached; iOS keeps rendering the
deterministic line.

| | |
|---|---|
| Reviewed pairs | 100 (35 model / 28 baseline / 37 tie) |
| Hallucinations | model 8, baseline 0 |
| Reviewer | `claude-opus-5-5`, from the sheet and rubric only |
| Distinct positions in the sample | 46 |

## How it was run

- **Device.** iPhone 18 Pro Max simulator, iOS 27.0 (24A434), on an Apple M4 host with Apple
  Intelligence enabled. The real app was run under `BENCHMARK_MODE` with the facts file pushed to
  `Documents/golden/candidates.json`. The code was `fix/222-created-pins-only` at `9d64ecb1`
  (PR #240), because the 2026-12 file is not on `main` yet.
- **Three passes over the 100 cases.** That makes 300 rows, in
  [`data/foundation-models-2026-12/results.jsonl`](data/foundation-models-2026-12/results.jsonl).
  One pass cannot reach the 100-row bar: the export keeps only answers that today's validator would
  show, and that is about 45 per pass.
- **`scoreDeviceRun`.** No disagreements: it agrees with the device's own validator on all 297
  scored rows. 137 of 297 model answers pass the validator. 150 are vetoed as an echo of the prompt
  and 10 for explaining why the engine's move was better. 3 rows hit Apple's safety guardrails and
  produced no answer.
- **Latency.** Complete in 853 ms at p50 and 1062 ms at p95. This is simulator time on the host's
  GPU, not phone time.
- **Export and review.** `exportAuditPack` drew 100 of the 137 eligible pairs at the default seed.
  The filled sheet and the key are next to the results, so the verdict can be re-scored with
  `./gradlew :evals:scoreAudit -Preview=../docs/benchmarks/on-device-ai/data/foundation-models-2026-12/audit-review.jsonl -Pkey=../docs/benchmarks/on-device-ai/data/foundation-models-2026-12/audit-key.json -Pgate=false`.

**The code has moved on since this run.** It was recorded and audited before #241 and #249 landed:
- #241 quotes the win-chance loss rounded instead of truncated. So on the 14 positions where the two
  differ, today's prompt is not the one the device saw.
- #249 adds a rule that rejects a class word contradicting the grade. That rule now rejects the
  "which makes it bad" answer below.

Re-scored on `main` after both, `scoreDeviceRun` accepts 185 of 297 model answers instead of 137 and
reports 50 disagreements. Those come from the code changes, not from the run. The verdict holds
for the pack as checked in. A pack exported from this run on today's code would draw different
rows.

46 distinct positions in 100 rows is a limit of the golden set, not a choice. Only about half of
its 100 positions ever produce a shown answer, so any 100-row sample repeats positions. At
temperature 0.2 the repeats are often word-for-word the same answer. Read the counts below as about
46 positions weighted by how often each was drawn.

## What decided it

Read after the sheet was filled, with the key:

- **When the model adds a true fact, it wins.** It wins 15 of the 16 rows where it states a non-BEST
  move's win-chance cost (`"It dropped your winning chances by 5%"`, which `DeterministicCoach` does
  not say). It also wins 20 of the other 36 rows, each time by naming a listed motif the baseline
  leaves out: center control, a threat, a defence.
- **When the move was BEST, naming the engine's alternative loses.** In 32 rows (15 positions) the
  move was graded BEST and the model still named another move as better or preferred: 22 baseline
  wins, 10 ties, no model wins. Inside 10 cp that gap is search noise, which is why
  `DeterministicCoach` says nothing, and on four of those positions the played move actually scored
  *higher* than the named alternative. These are not flagged as hallucinations, because the facts do list a `betterMove`.
  `MoveCoachResponseValidator` already vetoes the version that explains *why* the alternative was
  better, but not this bare one.
- **`hangs-piece` rows are all ties (16).** The model only rewords the baseline sentence.
- **The 8 flags come from 3 claims on 4 positions:**
  - 5× "a pawn push with tactical features" (`opening-076`, `opening-088`), when the only motif is
    `pawn-push`.
  - 2× "the next move c4" (`opening-022`). c4 was the engine's alternative to Bg2 and scored worse,
    not a follow-up.
  - 1× an EXCELLENT move (1.1% lost) called "bad" right after "it was good" (`opening-072`).

  None of the flags involves a pin. That class is gone with the 2026-12 facts.

The FAIL does not hang on the most debatable flag. Without the five "tactical features" flags, the
model still has 3 hallucinations against 0.

## Not comparable with the 2026-11 audit

That audit replayed a different facts file. A re-export moves about a quarter of move classes from
search noise alone (`evals/golden/README.md`), so 27/10/13 there against 35/28/37 here is not a
change in the model. It also covered 50 rows, not 100.
