# iOS Move Coach: a prompt that stops asking for vetoed claims — 2026-12-12

The 2026-12-12 Foundation Models audit failed
([`foundation-models-coach-audit-2026-12.md`](foundation-models-coach-audit-2026-12.md), added by
PR #247, which had not merged when this was written).
The model was preferred on 55.6% of decided pairs, but it had 8 hallucinations against 0 for the
baseline. PR #248 added `MoveCoachResponseValidator` rules for what the audit flagged. Two of those
patterns came from `MoveCoachPromptBuilder.userPrompt` itself:

- **`The engine preferred X.` on a move graded BEST or BOOK.** Inside 10 cp that gap is search noise,
  which is why `DeterministicCoach` names no alternative there. The model ranked the alternative
  above the move played anyway (*"Bb2 is the better option"*). `validateBetterMoveRanking` now
  rejects that.
- **`Tactical features detected:` in front of every motif list.** Handed only `pawn-push`, the model
  copied the label back as a claim (*"a pawn push with tactical features"*).
  `validateTacticClaim` now rejects that.

This change omits the first line on BEST and BOOK, and relabels the second
`Features of this move:`. Nothing else in the prompt moved. The new label is long enough that a line
holding the shortest motif (`pin`) still clears the echo rule's 20-character minimum, and a test
pins that for every motif `MotifDetector` can emit.

**Result: the blind audit passes for the first time.** The validator was the same in both arms
(#248). The new prompt shows 162 of 297 answers. A same-hour control with the old prompt shows 86
of 296. None of #248's three rules fires on a treatment answer. Claude's blind review of 100 shown
pairs preferred the model on 53, the deterministic line on 2, and called 45 ties: 96.4% of decided
pairs. It flagged 0 hallucinations on either side. A second, independently briefed rater also
scored it PASS (77 / 6 / 17, 0 against 0). The verdict is recorded in `evals/audits/history.jsonl`.

**What this does not decide.** Foundation Models is still not attached to the iOS Move Coach.
Attaching it is a separate change and a product decision, and this audit only clears the Layer 4
bar it needs. Read the PASS with these limits:

- **The sample leans on the positions the model handles best.** 63 of its 100 rows are BEST moves,
  and it covers 54 distinct positions. Answers still go unshown on 136 of 198 rows below BEST,
  mostly as echoes of the win-chance fact line. On those rows the player sees `DeterministicCoach`,
  so this audit says nothing about them.
- **The hallucination half rests on zero flags.** It requires the model's count to be no higher
  than the baseline's, which is 0, so one flag would have failed it. Both raters found none. The
  previous audit found 8 on the old prompt, and every category it flagged is now either gone from
  the prompt or vetoed by #248.
- **Simulator, not phone.** Generation took 910 ms at the median, on the host's GPU.

## How it was run

- **Device.** The "FM audit 2026-12" simulator (iPhone 18 Pro Max, iOS 27.0, 24A434) on an Apple M4
  host with Apple Intelligence enabled. That is the simulator the 2026-12 audit used. The real app
  ran under `BENCHMARK_MODE` with the facts file pushed to `Documents/golden/candidates.json`.
- **Facts.** `evals/golden/move-coach-facts-2026-12.json`, with one correction made first. Fourteen
  of its baseline sentences quoted the win-chance loss truncated ("by 13%" for 13.98). They predate
  #241, which rounds the loss; #241 rewrote the 2026-11 file's sentences but not this file's.
  Uncorrected, the prompt said `It drops your winning chances by 14%.` and then quoted a
  baseline sentence that said 13%. The sentences now carry the rounded figure; the assessments are
  unchanged.
- **Two arms, three passes each, back to back in the same hour.** Each pass runs the 100 cases once.
  - **Treatment:** this branch, the new prompt plus #248's validator as of `23c8448b`.
  - **Control:** #248 at `23c8448b`, the old prompt plus the same validator.

  Only the prompt differs, so the control isolates it. The recorded 2026-12 run is not a clean
  comparison: it used the pre-#241 prompt, which truncated the loss in both the fact line and
  the baseline sentence, and its device validator predates #248. It is in the table for reference.
- **`scoreDeviceRun`.** Each arm was scored with its own code checked out, because the echo rule is
  derived from the prompt. Both agree with the device's own validator on every scored row: 297 for
  the treatment and 296 for the control.
- **Data.** [`data/foundation-models-prompt-2026-12/`](data/foundation-models-prompt-2026-12/) holds
  `results.jsonl` (treatment, 300 rows), `results-control.jsonl` (300 rows), the filled audit sheet
  and its key.

## Validator results (300 rows per arm)

| | 2026-12 run (#247) | control: old prompt | **treatment: new prompt** |
|---|---|---|---|
| validator | device's, pre-#248 | #248 | #248 |
| answers shown | 137 / 297 | 86 / 296 | **162 / 297** |
| shown per pass | 45 / 47 / 45 | 29 / 28 / 29 | **54 / 55 / 53** |
| distinct positions with a shown answer | 47 | 30 | **59** |
| rejected as an echo of the prompt | 150 | 151 | 127 |
| ranks the alternative against a BEST move (#248) | n/a | 39 | **0** |
| claims a tactic on positional motifs (#248) | n/a | 6 | **0** |
| calls the alternative "the next move" (#248) | n/a | 3 | **0** |
| explains why the engine's move was better | 10 | 11 | 8 |
| guardrail refusals (no answer) | 3 | 4 | 3 |
| fluency violations | 53 | 55 | 46 |
| median generation time | 853 ms | 882 ms | 910 ms |

Re-scored with #248's validator, the 2026-12 run's answers would show 135 of 297. That number is
indicative only: the scorer rebuilds today's prompt, which rounds the loss, so it disagrees with the
device on 100 rows.

Where the gain comes from, by what the prompt change touched (rows shown / rows, control → treatment):

| | rows | control | treatment | prompt change |
|---|---|---|---|---|
| BEST or BOOK with an engine alternative (15 positions) | 45 | 0 | **45** | the `preferred` line is gone |
| BEST or BOOK without one (19 positions) | 57 | 51 | 55 | label only |
| graded below BEST (66 positions) | 198 | 35 | **62** | label only |

- **The first group is the omitted line, and it accounts for 45 of the 76 extra answers.** Given the
  alternative, the model named it on all 42 control rows that answered, and #248 vetoed every one.
  Without it, no answer on those rows names the alternative.
- **The third group changed only by its label, and still gained 27 answers.** Fewer answers restate
  the win-chance fact line: 100 of 198 contain "drops your winning chances", against 159 in the
  control. Echoes of that line are the largest rejection in both arms (96 treatment, 148
  control). Counted by position, the positions with an answer shown in at least two of three passes
  went from 11 to 20 of 66: 12 crossed that line and 3 crossed back (sign test p ≈ 0.035). The data
  does not say why a neutral label makes the model less likely to restate the fact lines. At
  temperature 0.2 the three passes of a position are correlated, so treat the position count, not
  the row count, as the sample size.
- **The echo rule still holds.** It rejects 127 treatment answers: 86 restate the win-chance line,
  31 the `preferred` line (on classes that still carry it) and 10 both. None match the new motif
  line.

## Blind audit

`exportAuditPack` drew 100 of the 162 eligible pairs at the default seed. Those 100 rows cover 54
distinct positions. A Claude reviewer (`claude-opus-5-5`) in a fresh context filled the sheet. It was told to read
only `audit-rubric.md` and the sheet: not the key, the results or the code.

| | |
|---|---|
| Reviewed pairs | 100 (53 model / 2 baseline / 45 tie) |
| Model preferred, of decided pairs | 96.4% (53 / 55) |
| Hallucinations | model 0, baseline 0 |
| Distinct positions in the sample | 54 |

By class, after unblinding (model / baseline / tie):

| | rows | model | baseline | tie |
|---|---|---|---|---|
| BEST, engine alternative in the facts | 27 | 17 | 0 | 10 |
| BEST, no alternative | 36 | 20 | 0 | 16 |
| EXCELLENT | 7 | 7 | 0 | 0 |
| GOOD | 5 | 5 | 0 | 0 |
| INACCURACY | 12 | 1 | 0 | 11 |
| MISTAKE | 11 | 3 | 2 | 6 |
| BLUNDER | 2 | 0 | 0 | 2 |

- **The model wins by adding a listed fact the baseline leaves out.** On BEST, EXCELLENT and GOOD
  moves `DeterministicCoach` states one motif. The model names the others in the list, for example
  center control, a defence, or development. Elsewhere it states the size of the loss
  (14 of its 53 wins quote a percentage).
- **On BEST moves that carry an alternative, the change shows in the audit.** In the 2026-12 audit
  the model named the alternative on all 32 such rows, and the reviewer preferred the baseline on 22
  of them and the model on none. Here those rows are 17 model wins and 10 ties. The model describes
  the move played and no longer mentions the alternative.
- **The baseline's two wins are one answer on two positions.** On `f5` and `f4`, both MISTAKEs that
  hang the pawn, the model wrote *"left a piece hanging and threatened something, but it dropped
  your winning chances by 18."* The loss has no unit, and "a piece" and "something" are vaguer than
  the baseline's *"Your pawn on f5 is attacked and nothing defends it."*
- **The ties are rewordings.** On INACCURACY and BLUNDER rows the shown answers mostly restate the
  baseline's hanging-piece sentence.

**Second rater.** A second fresh-context reviewer filled a clean copy of the same sheet. Its brief
added a checklist of hallucination types, but it worked under the same blindness rules. Its result:
77 model / 6 baseline / 17 tie, with 0 hallucinations against 0. The two raters put 72 of the 100
rows in the same category. On no row did one prefer the model and the other the baseline. Most of
the differences are the first rater's ties that the second gave to the model (24). The second rater
gave the baseline four extra rows:

- *"Qh4# … It also includes a pin as a feature."*, on two rows. The pin is in the facts, but the
  sentence copies the prompt's new label word.
- *"b4 was a bad move"*, on an INACCURACY, two rows. The second rater called this overstated but not
  false. #249's `validateMoveClassWords` rejects "bad" only on BEST and EXCELLENT moves, so it lets
  this through.

Its sheet is checked in as `audit-review-second-rater.jsonl`. The recorded verdict is the first
rater's.

**#249 does not change the run.** #249 merged into `main` during this work. It adds
`validateMoveClassWords`, which rejects a verdict word that contradicts the grade. #248 then merged
`main` and dropped its own "bad" rule (`validateVerdictAgainstClass`) in favour of #249's rule, so
#248 adds three rules, not four. The device ran #248's earlier four-rule validator. On the merged
code, the treatment is unchanged: 162 of 297 shown, and no disagreement with the device. The control
loses one shown answer, 86 → 85 of 296. On `opening-072` (EXCELLENT, 1.1% lost) the old prompt's
answer said the move was *"slightly risky"*. #249 rejects that; the old "bad" rule did not. The
tables above give the device's own verdicts.

## Reproduce

```bash
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug \
  -destination "id=<udid>" -derivedDataPath build/ios-dd CODE_SIGNING_ALLOWED=NO build
xcrun simctl install <udid> build/ios-dd/Build/Products/Debug-iphonesimulator/iosApp.app
mkdir -p "$(xcrun simctl get_app_container <udid> io.github.ber4444.chess.ios data)/Documents/golden"
cp evals/golden/move-coach-facts-2026-12.json \
  "$(xcrun simctl get_app_container <udid> io.github.ber4444.chess.ios data)/Documents/golden/candidates.json"
SIMCTL_CHILD_BENCHMARK_MODE=1 xcrun simctl launch <udid> io.github.ber4444.chess.ios
# one pass: 100 rows in Documents/bench_results.jsonl in under two minutes; copy it out before the
# next launch, which truncates it
./gradlew :evals:scoreDeviceRun -Pfile=../docs/benchmarks/on-device-ai/data/foundation-models-prompt-2026-12/results.jsonl
./gradlew :evals:scoreAudit -Pgate=false \
  -Preview=../docs/benchmarks/on-device-ai/data/foundation-models-prompt-2026-12/audit-review.jsonl \
  -Pkey=../docs/benchmarks/on-device-ai/data/foundation-models-prompt-2026-12/audit-key.json
```

`results-control.jsonl` belongs to #248's prompt (commit `23c8448b`), so score it with that code
checked out to reproduce the device's verdicts. Scored on this branch it shows 85 of 296, with one
disagreement. That disagreement is `opening-072`, which #249's class-word rule now rejects, and not
the prompt change: none of the control's echoes match a line this change removed.
