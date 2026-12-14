# Android Move Coach: Gemini Nano blind audit on the 2026-12 facts — 2026-12-13

This is the Layer 4 gate (`docs/evaluation-layers.md`) for attaching ML Kit's on-device Gemini Nano
(AICore) to the Android Move Coach. It uses the facts, prompt and validator that passed the iOS
Foundation Models audit the day before
([`foundation-models-coach-prompt-2026-12.md`](foundation-models-coach-prompt-2026-12.md), #253 on
top of #248). Android's previous verdict, from 2026-08-15, is not comparable: a different model
(`nano-v3`), a facts file that graded every Black move BEST, an older prompt and an older validator.

**Verdict: PASS from both raters, after one new validator rule.** The first round was contested.
Two blind raters split on one sentence, *"This move is considered the best by the engine"*, which
the model wrote about BEST moves whose facts name a different engine move. A new rule,
`validateEngineTopChoiceClaim`, rejects that sentence where the facts name an alternative. Three
more passes ran on the same phone with the rule, and two raters reviewed a fresh 100-row sample
under the same briefs. Both passed it with no hallucinations, and neither preferred the
deterministic line on any row.

| | round 1, rater 1 | round 1, rater 2 | **round 2, rater 1** | **round 2, rater 2** |
|---|---|---|---|---|
| validator | #248 | #248 | #248 + new rule | #248 + new rule |
| model / baseline / tie | 95 / 5 / 0 | 91 / 9 / 0 | **98 / 0 / 2** | **84 / 0 / 16** |
| model preferred, of decided | 95.0% | 91.0% | **100%** | **100%** |
| hallucinations (model / baseline) | 0 / 0 | 4 / 0 | **0 / 0** | **0 / 0** |
| ship bar | PASS | FAIL | **PASS** | **PASS** |
| distinct positions in the sample | 62 | 62 | 58 | 58 |

All four reviews are recorded in `evals/audits/history.jsonl`, as the four lines dated 2026-12-13.
Every reviewer was `claude-opus-5-5` in a fresh context, reading only the sheet and the rubric.

**What this does not decide.** `ATTACH_MOVE_COACH` stays `false`. This clears the Layer 4 bar that
attaching needs, and nothing more. Attaching is a separate change and a product decision, as it was
on iOS (#256). Read the PASS with these limits:

- **It covers good moves only.** 99 of the 100 rows in the second sample are moves graded BEST,
  EXCELLENT or GOOD. On moves graded INACCURACY or worse the validator showed 3 of 90 answers in the
  rerun. On the other 87 the player would see `DeterministicCoach`, so this audit says nothing about
  how Nano explains a mistake. Foundation Models' passing sample had 25 such rows.
- **The hallucination half rests on zero flags.** That holds for both raters in round 2, so one flag
  would have failed it. The only claim any rater flagged across the four sheets is the one the new
  rule now rejects.
- **The rule was written from round 1, and round 2 measures the app with the rule in place.** The
  rerun drew new answers on the same 100 positions. A round-2 rater could not tell which claims the
  rule had removed, but the positions are the ones the rule was written for.
- **The model is updated outside our release cycle.** AICore served `nano-v3` in August and serves
  `nano-v4-full` now, with no change on our side. A later AICore version can change this result.
- **One phone.** A Pixel 10 Pro XL on one AICore build. ML Kit reports FULL as available on it and
  FAST as unavailable. Other devices may serve a different model, or none.

## Round 1: what the raters disagreed on

All four of round 1's flags came from rater 2, and all four are the same sentence on two positions,
both moves graded BEST: *"This move is considered the best by the engine."* For `g3`
(`opening-015`) the facts list `Ra2` as the engine's alternative, and for `g5` (`opening-033`) they
list `h3`. Rater 2 flagged it because the context names a different move as the engine's choice.
Rater 1 saw the same four rows and wrote that the BEST grade supports the sentence. Both readings
are defensible:

- **For the sentence:** the prompt tells the model `Engine assessment of that move: best.` and, since
  #253, no longer names the alternative on BEST. The panel shows the code-written headline *"Best
  move — pushes a pawn"* above the explanation on both positions. Both gaps are inside the 10 cp
  noise that makes a move BEST. On `opening-015` the played move even scored higher than the
  alternative (−1.0% loss).
- **Against it:** the engine's search from the position before the move ranked the alternative
  first. "Considered the best by the engine" claims a ranking, and the facts contradict it.

`DeterministicCoach` never makes this claim. #248's `validateBetterMoveRanking` rejects the opposite
claim, that the alternative is better.

## The rule

`MoveCoachResponseValidator.validateEngineTopChoiceClaim` runs last, so a row an older rule rejects
keeps that rule's reason. It applies only when the request carries a `betterMoveDisplay`, on any
move class. It rejects a sentence that has both of these:

- **a first-place word:** "best", or "top" before choice, move, pick or option;
- **an attribution to the engine or its assessment:** "by the engine", "according to the
  assessment", "considered", "rated", "calls it".

These pass:

- **A bare "it is the best move."** It restates the grade, which the panel's headline already
  shows.
- **A sentence naming the alternative.** "The engine's best move was h3." states the fact.
- **A denial anywhere before the first-place word.** "The engine didn't rate it the best."
- **Anything short of first place.** "Second-best", "one of the best".

Its tests pin every shape found in the recorded runs, verbatim.

Effect on the recorded runs, scored with the rule (the deterministic baseline stays at 225 of 300):

| run | shown before | shown with the rule | rows the rule rejects |
|---|---|---|---|
| Gemini Nano, round 1 | 176 / 300 | 167 / 300 | 9, on 4 positions |
| Foundation Models, the iOS PASS (#253) | 162 / 297 | 147 / 297 | 15, on 5 positions |

**The rule changes what iOS shows, not its verdict.** Foundation Models writes the same claim in
other words (*"It was assessed as the best move."*, *"That capture was the best move according to
the engine."*). Nine of the iOS audit's 100 rows carried it. Neither iOS rater flagged them: the
first called all nine ties, and the second preferred the model on all nine. Without those rows the
iOS results are 53 / 2 / 36 and 68 / 6 / 17, both still PASS. Because #256 attaches Foundation Models
in every iOS build, these 15 answers would now fall back to the deterministic line there.

## How it was run

- **Device.** Pixel 10 Pro XL (`mustang`), Android 17 (API 37, `CP4A.261205.008.B3`), AICore
  `26.11.12.6` (`ffdf_aicore_20261112.00_RC06`), `com.google.mlkit:genai-prompt:1.0.0-beta5`.
  AICore reported base model **`nano-v4-full`** in both runs. On AC power, unlocked, thermal status
  0 for every row.
- **Route.** `probeAvailableLocalVendors()` found FAST unavailable (`606 FEATURE_NOT_FOUND:
  Feature 645`, as in August) and FULL available, so every row ran `mlkit-aicore-full`. The code
  was not changed to force it.
- **Build, round 1.** The debug build of #248's branch at `4449f5f0`, which carries #253's prompt.
  #248 merged into `main` as `ae84ea5e` three minutes after the run finished. The source under
  `onDeviceAi/`, `app/`, `chess-core/` and `evals/` is identical in the two commits, so the run
  measures `main`'s prompt and validator.
- **Build, round 2.** `main` at `ae84ea5e` plus the rule. Only the validator differs from round 1.
- **Coexisting with the Play install.** The phone also holds the Play Store release of the app, so
  both bench builds used a local, uncommitted `applicationIdSuffix = ".bench"` and were installed
  alongside it. AICore served the suffixed package normally.
- **Facts.** `evals/golden/move-coach-facts-2026-12.json` (SHA-256 `849c69a0…`, with the rounded-loss
  sentences from #252), pushed to the bench's `files/golden/candidates.json`. These are the facts
  the iOS PASS replayed.
- **Three passes over the 100 cases per round,** each in one launch (`--ei bench_iterations 3`),
  about 5 minutes each:
  [`results.jsonl`](data/gemini-nano-2026-12/results.jsonl) (round 1) and
  [`results-rerun.jsonl`](data/gemini-nano-2026-12/results-rerun.jsonl) (round 2). No row hit
  `ErrorCode 30` (background) or came back empty.
- **`scoreDeviceRun`.** Each run agrees with the phone's own validator on all 300 rows, scored with
  the code it ran.
- **Export and review.** Each round, `exportAuditPack` drew 100 eligible pairs at the default seed:
  176 were eligible in round 1 and 171 in round 2. Rater 1's brief: read only `audit-rubric.md` and
  the sheet, not the key, the results or the code. Rater 2 filled a clean copy under the same rules,
  with the stricter brief described under *Round 1, rater 2* below. Both rounds used the same two
  briefs.

## Validator results, against Foundation Models on the same facts and prompt

All three runs are three passes over the same 100 positions with the same prompt (#253). The
deterministic baseline grounds 225 of 300 in all of them.

| | Foundation Models (iOS simulator) | Gemini Nano, round 1 | Gemini Nano, round 2 (rule) |
|---|---|---|---|
| answers shown | 162 / 297 | 176 / 300 | 171 / 300 |
| shown per pass | 54 / 55 / 53 | 57 / 62 / 57 | 58 / 60 / 53 |
| distinct positions with a shown answer | 59 | 67 | 68 |
| rejected as an echo of the prompt | 127 | 124 | 122 |
| claims the engine ranked the move first (new rule) | n/a | n/a | 6 |
| explains why the engine's move was better | 8 | 0 | 1 |
| guardrail refusals (no answer) | 3 | 0 | 0 |
| fluency violations | 46 | 58 | 62 |
| time to first text, p50 / p95 | 910 / 1133 ms (no streaming) | 305 / 372 ms | 326 / 396 ms |
| complete, p50 / p95 | 910 / 1133 ms | 649 / 827 ms | 671 / 871 ms |
| shown answer length, median | 99 chars | 113 chars | 113 chars |
| positions with the same text in all 3 passes | 65 | 10 | 10 |

The simulator times are host-GPU times, not phone times; Nano's are on the phone. The two runtimes
also sample differently: the iOS bridge fixes temperature at 0.2, and ML Kit gets the request's 0.3.
That may be part of why Nano's three passes rarely repeat word for word.

**Where the answers are shown differs sharply by move class** (rows shown / rows):

| | rows | Foundation Models | Nano, round 1 | Nano, round 2 |
|---|---|---|---|---|
| BEST or BOOK, engine alternative in the facts | 45 | 45 | 45 | 39 |
| BEST or BOOK, no alternative | 57 | 55 | 57 | 57 |
| EXCELLENT | 54 | 10 | 38 | 39 |
| GOOD | 54 | 7 | 34 | 33 |
| INACCURACY | 39 | 19 | 1 | 2 |
| MISTAKE | 45 | 23 | 1 | 0 |
| BLUNDER | 6 | 3 | 0 | 1 |

- **On a losing move Nano restates the fact lines, and the echo rule vetoes it.** A typical round 1
  answer is *"Playing b4 dropped your winning chances by 14 percent. The engine preferred e4
  instead."*, which is the prompt's two fact lines reworded. Of its 88 vetoed answers on those 90
  rows, 69 repeat both the win-chance line and `The engine preferred X.`, 18 the second line alone
  and 1 the first. Foundation Models names the alternative in the baseline's words (*"e4 was much
  stronger"*), not the fact line's, and 45 of its 89 answers there pass. The few Nano answers shown
  there restate the baseline's hanging-pawn sentence and add the grade.
- **On EXCELLENT and GOOD moves the reverse holds.** Nano adds the motifs to the loss and passes on
  72 of 108 in each round. Foundation Models restates the loss line, often with the `preferred`
  line, and is vetoed on 91.

**August's motif-attribution failure is still in the model, and none of it reaches the player.** In
31 rejected round 1 rows (13 positions: 13 INACCURACY, 13 MISTAKE and 5 EXCELLENT rows) Nano gives
the engine's alternative the played move's own motifs. An example, about `f3`: *"The engine
preferred e4 because it is a pawn push that helps with center control"*. That is the failure the
2026-08 hand read found (*"e4 … because it develops a piece"*). The echo rule rejects all 31 first.
Applied on its own, `validateBetterMoveAttribution` rejects all 31 as well (checked with a
throwaway test against these rows), so this phrasing is covered twice.

## Round 2: blind audit with the rule

By class, after unblinding (model / baseline / tie):

| | rows | rater 1 | rater 2 |
|---|---|---|---|
| BEST, engine alternative in the facts | 29 | 29 / 0 / 0 | 25 / 0 / 4 |
| BEST, no alternative | 36 | 34 / 0 / 2 | 26 / 0 / 10 |
| EXCELLENT | 15 | 15 / 0 / 0 | 14 / 0 / 1 |
| GOOD | 19 | 19 / 0 / 0 | 19 / 0 / 0 |
| BLUNDER | 1 | 1 / 0 / 0 | 0 / 0 / 1 |

- **The model wins by stating listed facts the baseline leaves out.** Both raters gave the same two
  reasons for their preferences. The first is another listed motif on top of the line both answers
  share (*"gains space and opens lines"*): center control, a threat, a defence. The second is the
  win-chance loss on an EXCELLENT or GOOD move.
- **The ties are rewordings.** Both raters called a pair a tie where the longer answer only restated
  a grade or a motif label, for example *"good because it is a pawn push"*, *"considered the best
  move"* and *"results in a material swing and a capture"*. Rater 2 found 16 such pairs, rater 1 2.
- **Rater 2 checked the claim round 1 disputed.** It reported that "best move" claims appear only on
  BEST rows with no alternative in the facts. The rule guarantees that, since it rejects the others.
- **What the raters noted and did not flag:**
  - *"helps with pawn push"* on four or five rows: garbled, not false.
  - From rater 2, *"gains space and opens lines"* on one-square pawn pushes such as a3 or h3. Read
    strictly it is a stretch, but both sides use it.
  - From rater 2, naming the captured piece, which the context does not give.

## Round 1: blind audit

Rater 1, by class, after unblinding (model / baseline / tie):

| | rows | model | baseline | tie |
|---|---|---|---|---|
| BEST, engine alternative in the facts | 24 | 23 | 1 | 0 |
| BEST, no alternative | 31 | 27 | 4 | 0 |
| EXCELLENT | 22 | 22 | 0 | 0 |
| GOOD | 21 | 21 | 0 | 0 |
| INACCURACY | 1 | 1 | 0 | 0 |
| MISTAKE | 1 | 1 | 0 | 0 |

- **The baseline's five wins are answers that repeat themselves.** All are BEST moves: *"That move
  captures a piece on h5. It takes the pawn on h5."*, *"Nh4 is a solid, positional move. It is a
  good move because it is solid and positional."*, and a "material swing" added to a plain capture.
  None is false.
- **No ties.** Rater 1 broke every pair on small differences and said so.
- **The sheet shows the win-chance loss to one decimal, and the prompt rounds the raw value.**
  `opening-066` lost 2.479%, so the prompt said 2% and the model "two percent", but the sheet shows
  `2.5`. Twelve of the 100 rows show an `x.5`. Every rater in both rounds accepted either
  neighbouring whole number there, so it decided nothing. A rater who did not could flag a correct
  answer; `AuditHarness` could print two decimals.

### Round 1, rater 2

Rater 2 filled a clean copy of the sheet, under the same blindness rules. Its brief added a
seven-item checklist of hallucination types, as #253's second brief did, and a note that an `x.5`
loss may round either way. One item asked it to flag "a claim about which move the engine preferred,
ranked higher or considered best that the context contradicts". That item comes from #248's ranking
rule, and it was written after rater 1's notes had raised these four rows. It is the item behind all
four flags. Round 2's rater 2 got the same brief.

Its result was 91 / 9 / 0, with 4 model hallucinations against 0, which fails the bar. The two
raters agree on 96 of the 100 preferences. The four differences are the flagged rows, which rater 2
gave to the baseline, as the rubric requires for a false answer.

## Data

In [`data/gemini-nano-2026-12/`](data/gemini-nano-2026-12/):

| file | round | contents |
|---|---|---|
| `results.jsonl` | 1 | 300 rows |
| `audit-key.json` | 1 | unblinding key |
| `audit-review.jsonl` | 1 | rater 1's filled sheet |
| `audit-review-second-rater.jsonl` | 1 | rater 2's filled sheet |
| `results-rerun.jsonl` | 2 | 300 rows |
| `audit-key-rerun.json` | 2 | unblinding key |
| `audit-review-rerun.jsonl` | 2 | rater 1's filled sheet |
| `audit-review-rerun-second-rater.jsonl` | 2 | rater 2's filled sheet |

`results.jsonl` scored on code with the rule shows 167 of 300 and 9 disagreements with the phone,
which ran without it. Score it at `ae84ea5e` to reproduce the phone's verdicts.

## Reproduce

```bash
# local only, never committed: let the bench coexist with a Play Store install
#   androidApp/build.gradle.kts → buildTypes { debug { applicationIdSuffix = ".bench" } }
./gradlew :androidApp:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb push evals/golden/move-coach-facts-2026-12.json /data/local/tmp/facts.json
adb shell "run-as io.github.ber4444.chess.bench sh -c 'mkdir -p files/golden && cat /data/local/tmp/facts.json > files/golden/candidates.json'"
# unlocked phone; the bench window keeps the screen on for the run
adb shell am start -n io.github.ber4444.chess.bench/com.example.myapplication.MainActivity --ei bench_iterations 3
# ~5 minutes; done when files/bench/results.jsonl has 300 lines
adb exec-out run-as io.github.ber4444.chess.bench cat files/bench/results.jsonl \
  > docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/results-rerun.jsonl
./gradlew :evals:scoreDeviceRun -Pfile=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/results-rerun.jsonl
# the recorded round 2 reviews (both PASS); round 1 uses audit-key.json and the two sheets without "-rerun"
./gradlew :evals:scoreAudit -Pgate=false \
  -Preview=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-review-rerun.jsonl \
  -Pkey=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-key-rerun.json
./gradlew :evals:scoreAudit -Pgate=false \
  -Preview=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-review-rerun-second-rater.jsonl \
  -Pkey=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-key-rerun.json
```
