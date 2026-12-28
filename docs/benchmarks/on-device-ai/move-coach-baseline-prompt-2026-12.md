# Move coach prompt: does it need the deterministic sentence? — December 2026

[#224](https://github.com/ber4444/compose-multiplatform-chess/issues/224) asked whether
`MoveCoachPromptBuilder` should stop putting `DeterministicCoach`'s sentence in the prompt
(`Baseline explanation: "…"`). The reason given was that about half of Foundation Models' answers
were rejected as echoes of the prompt.

**Answer: no. Keep the sentence.** Removing it made every measure worse. The echo rejections were
never of that line. They match the fact line `It drops your winning chances by N%.` and sometimes
`The engine preferred X.`, which the model restates as part of its answer. The prompt is unchanged.

## Method

- **Model.** Foundation Models on an iPhone 18 Pro Max simulator (iOS 27.0) on an Apple M4 host
  running macOS 27.2, through the real app under `BENCHMARK_MODE` (`IosBenchRunner`).
- **Facts.** All runs replay `evals/golden/move-coach-facts-2026-11.json`, so every variant sees the
  same 100 assessed positions. Twelve of its deterministic sentences quoted a truncated loss (7.53
  as "7%"). They are rewritten to the rounded figure `DeterministicCoach` now prints, so the
  sentence and the prompt's fact line agree.
- **Variants.** Each variant is a different `userPrompt`, built into its own app binary:
  - **A**: the prompt as it is.
  - **B**: without the `Baseline explanation:` line.
  - **C**: with the line, and the task ending "…in your own words rather than restating the
    baseline explanation."
- **Runs.** Each variant ran twice over the 100 positions.
- **Validator scoring.** `./gradlew :evals:scoreDeviceRun` scored each run with that variant's
  prompt code checked out, because the echo rule is derived from the prompt. Scorer and device
  agreed on every row of all six runs.
- **Blind audit.** The audit used the shown answers of run 1 of each variant: A 48, B 43, C 79,
  170 pairs in all. They were pooled into one shuffled sheet with
  `exportAuditPack -Psurface=pairs`. The reviewer could not tell which variant a row came from, or
  which answer was the model's. The sheet was then unblinded per variant.

## Validator results (100 positions per run; run 1 / run 2)

| | A: as is | B: no baseline line | C: "own words" |
|---|---|---|---|
| answers shown | 48 / 48 | 43 / 41 | **79 / 80** |
| rejected as an echo | 49 / 50 | 50 / 51 | **11 / 12** |
| rejected for explaining the better move | 2 / 2 | 6 / 7 | 7 / 6 |
| guardrail refusals (no answer) | 1 / 0 | 0 / 0 | 3 / 2 |
| answer contains the whole deterministic sentence | 49 / 47 | 0 / 0 | 11 / 11 |
| fluency violations | 21 / 19 | 27 / 26 | 34 / 35 |
| median generation time | 875 / 890 ms | 1015 / 1008 ms | 1317 / 1168 ms |

Which prompt lines the echoes match (echo rows, run 1 / run 2):

| | win-chance line only | engine-preferred line only | both | `Baseline explanation:` line |
|---|---|---|---|---|
| A | 32 / 31 | 0 / 1 | 17 / 18 | 0 / 0 |
| B | 27 / 25 | 10 / 11 | 13 / 15 | n/a |
| C | 8 / 8 | 2 / 2 | 1 / 2 | 0 / 0 |

Without the sentence (B) the model stops copying it, but it still restates the facts. It now
restates the engine's better move more often, so B shows fewer answers than A.

## Blind audit (run 1 of each variant; reviewer `claude-opus-5-5`)

| | A | B | C |
|---|---|---|---|
| pairs reviewed | 48 | 43 | 79 |
| model / baseline / tie | 22 / 12 / 14 | 20 / 15 / 8 | 39 / 21 / 19 |
| model preferred, of decided pairs | 64.7% | 57.1% | 65.0% |
| model answers flagged false | 6 (12.5%) | 9 (20.9%) | 13 (16.5%) |
| baseline answers flagged false | 0 | 0 | 0 |
| **per 100 positions: net preference, wrong answers shown** | **+10, 6** | **+5, 9** | **+18, 13** |

All three verdicts are recorded in `evals/audits/history.jsonl` as INCOMPLETE: fewer than 100 pairs,
and the model is flagged more often than the baseline.

What was flagged:

| | A | B | C |
|---|---|---|---|
| a pin already on the board credited to the move ("e4 creates a pin with the bishop on b2") | 6 | 3 | 6 |
| a move-class word that contradicts the grade ("a mistake" for an inaccuracy or a blunder, "bad" or "risky" for a best move) | 0 | 3 | 3 |
| a hanging pawn given as a reason the move was good | 0 | 2 | 1 |
| other invented claims (center control that was not detected, the better move read as the opponent's reply) | 0 | 1 | 3 |

## Verdict

- **B is worse than the prompt as it is on every measure.** It shows fewer answers, has a lower
  preference rate, a higher flag rate and a lower net per 100 positions. The sentence stays.
- **C is a trade-off, not a fix.** It shows 31 more model answers per 100 positions, at the same
  preference rate as A. It also shows 13 wrong answers per 100 against A's 6, and answers about
  0.3–0.4 s slower. The flag rates (12.5% and 16.5%) are not distinguishable at these sample sizes
  (Fisher p ≈ 0.6). Wrong answers shown per 100 positions is what a player sees, so C is not
  adopted now.
- **Most flags do not depend on the prompt variant.** Five of A's six flags and five of C's narrate a
  pin that stood on the board before the move
  ([#222](https://github.com/ber4444/compose-multiplatform-chess/issues/222)): `MotifDetector`
  reported any pin after the move as the move's `pin` motif, and the model said the move made it.
  The sixth pin flag in each, on `Qh4#`, is a pin the queen did make. Three more of C's flags are a
  class word that contradicts the grade ("a mistake" for a blunder). Both are now fixed; see
  [After #222 and the class-word rule](#after-222-and-the-class-word-rule).
- **No ship decision changes.** No phone attaches a model to the Move Coach, and no variant passes
  the audit's hallucination bar.

## After #222 and the class-word rule

Two fixes for the two largest flag classes. The class-word rule was re-scored on the recorded runs.
The pin fix cannot be, because it changes the prompt. There was no new simulator run.

- **[#240](https://github.com/ber4444/compose-multiplatform-chess/pull/240) reports a pin or skewer
  only if the move created it** ([#222](https://github.com/ber4444/compose-multiplatform-chess/issues/222)).
  `MotifDetector` keeps only the lines on the board after the move that were not there before it,
  and `MoveAssessor` drops `hangs-piece` from moves graded GOOD or better. The regenerated
  `evals/golden/move-coach-facts-2026-12.json` has one `pin` row where the 2026-11 file had nine:
  `opening-008` (`Qh4#`), where the queen on h4 does pin h2 against h1. `opening-024` (`gxh5`,
  BEST) loses its `hangs-piece`, and its baseline sentence becomes "It takes the pawn on h5."
- **`MoveCoachResponseValidator.validateMoveClassWords`** rejects a class word that contradicts
  `moveClassName`, such as "a mistake" for a blunder or an inaccuracy, or "an inaccuracy" for a
  mistake. It also rejects "bad", "risky", "weak" or "poor" about a BEST or EXCELLENT move. Only
  verdicts about the played move count ("g4 was a mistake", "it is risky"), not negations or
  verdicts about another piece or move.

**The class-word rule replays exactly.** `scoreDeviceRun` was run on each file with that variant's
prompt checked out. The rule rejected only these answers. `scoreDeviceRun` lists them as
disagreements with the device, which ran without the rule.

| run | answers the new rule rejects | answers shown, before → after |
|---|---|---|
| A1, A2 | none | 48 → 48, 48 → 48 |
| B1, B2 | `opening-024` (best, "is bad"), `opening-064` (blunder, "a mistake"), `opening-090` (best, "is risky") | 43 → 40, 41 → 38 |
| C1 | `opening-058`, `opening-064` (blunders), `opening-068` (an inaccuracy), all "a mistake" | 79 → 76 |
| C2 | `opening-058`, `opening-068` | 80 → 78 |

Each run-1 rejection is an answer the audit flagged, and each run-2 rejection repeats a run-1 answer
nearly word for word. The rule rejected no answer the audit accepted.

**The pin fix cannot be replayed.** The recorded answers came from prompts that listed the pin and
whose baseline sentence named it ("Your bishop on b2 pins the pawn on g7 against the rook on h8").
On the 2026-12 facts those positions have different motifs and a different baseline sentence, so the
model would be answering a different prompt. The best case below assumes that a model not told
about a pin or a hanging piece stops claiming one. The deterministic sentence is then shown in place
of each such answer.

What happens to the audit's flags (run 1):

| | A | C |
|---|---|---|
| model answers flagged false | 6 | 13 |
| rejected by the class-word rule (measured) | 0 | 3 |
| built on a pin or hanging piece the 2026-12 facts no longer list (best case, not measured) | 5 | 6 |
| **left** | **1** | **4** |

Both variants keep the `Qh4#` flag ("the pin leads to the checkmate"). C also keeps three others:
center control claimed for `g3` and `g6`, and the engine's better move `Qxd4` read as the opponent's
reply. No validator rule checked either kind of claim at the time.

**[#251](https://github.com/ber4444/compose-multiplatform-chess/issues/251) added both rules**
(`validateCenterClaim`, `validateBetterMoveAsReply`). Replayed on the recorded answers, they are the
only rules to reject these, all flagged by the audit in run 1:

| run | answers only the new rules reject |
|---|---|
| A1, A2 | none |
| B1, B2 | `opening-034` ("weakens control of the center", about a move that covers it) |
| C1 | `opening-027` (`Qxd4` as the opponent's reply), `opening-054` (`g6`), `opening-088` (`b5` "targets the center") |
| C2 | `opening-027`, `opening-088` |

`g3` (`opening-038`) is also covered, but #248's ranking rule already rejected that answer. The
rules change nothing in the recorded iOS and Android runs that passed their audits, and never
reject the deterministic line.

Per 100 positions, using answers shown, wrong answers shown, and model wins minus baseline wins:

| | A | C |
|---|---|---|
| as recorded | 48, 6, +10 | 79, 13, +18 |
| with the class-word rule | 48, 6, +10 | 76, 10, +21 |
| with both fixes, best case | 43, 1, +15 | 70, 4, +27 |

**Verdict: C does not replace A.** Even in the best case, C shows 4 wrong answers per 100 positions
against A's 1. In return it shows 27 more answers and gains 12 points of net preference. The flag
rates (5.7% and 2.3%) cannot be told apart at these sizes (Fisher p ≈ 0.65). The numbers do not
clearly favour C, so the prompt stays as it is.

**Next: run A and C again on the 2026-12 facts.** That measures the pin fix, which this page can
only estimate. The new file also moved for an unrelated reason. Each case gets two 1 s Stockfish
searches, which don't repeat, so 27 of 100 move classes differ from the 2026-11 file
(`opening-032` went from GOOD to INACCURACY). Compare A and C with each other on that file, not with
the numbers on this page.

## Reproduce

```bash
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug -sdk iphonesimulator \
  -destination "platform=iOS Simulator,id=<udid>" -derivedDataPath build/ios-dd CODE_SIGNING_ALLOWED=NO build
xcrun simctl install <udid> build/ios-dd/Build/Products/Debug-iphonesimulator/iosApp.app
cp evals/golden/move-coach-facts-2026-11.json \
  "$(xcrun simctl get_app_container <udid> io.github.ber4444.chess.ios data)/Documents/golden/candidates.json"
SIMCTL_CHILD_BENCHMARK_MODE=1 xcrun simctl launch <udid> io.github.ber4444.chess.ios
# 100 rows land in Documents/bench_results.jsonl in about two minutes
./gradlew :evals:scoreDeviceRun -Pfile=<results.jsonl>
./gradlew :evals:exportAuditPack -Pfile=<results.jsonl>
```

`Documents/golden/` does not exist after a fresh install. Create it before the copy. Rebuild for
each prompt variant, and score each run with the same prompt code checked out.

The raw runs (`results-{A,B,C}{1,2}.jsonl`), the pooled pairs, the filled-in audit sheet and its key
are in [`data/ios-fm-baseline-prompt-2026-12/`](data/ios-fm-baseline-prompt-2026-12/).
