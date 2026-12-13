# Android Move Coach: Gemini Nano blind audit on the 2026-12 facts — 2026-12-13

This is the Layer 4 gate (`docs/evaluation-layers.md`) for attaching ML Kit's on-device Gemini Nano
(AICore) to the Android Move Coach. It uses the facts, prompt and validator that passed the iOS
Foundation Models audit the day before
([`foundation-models-coach-prompt-2026-12.md`](foundation-models-coach-prompt-2026-12.md), #253 on
top of #248). Android's previous verdict, from 2026-08-15, is not comparable: a different model
(`nano-v3`), a facts file that graded every Black move BEST, an older prompt and an older validator.

**Verdict: contested — PASS from one rater, FAIL from the other, on a single sentence.** Two
Claude reviewers, each in a fresh context, filled the same blind sheet of 100 shown pairs. Both
preferred the model by a wide margin. They split on whether one recurring sentence is a
hallucination, and the bar fails on any model flag, because the baseline has none.

| | first rater | second rater (stricter brief) |
|---|---|---|
| Preference (model / baseline / tie) | 95 / 5 / 0 | 91 / 9 / 0 |
| Model preferred, of decided pairs | 95.0% | 91.0% |
| Hallucinations (model / baseline) | 0 / 0 | **4** / 0 |
| Ship bar | PASS | FAIL |

Both reviews are recorded in `evals/audits/history.jsonl`, as the last two lines of 2026-12-13.
Both reviewers are `claude-opus-5-5`, working from the sheet and the rubric only. The 100 rows cover
62 distinct positions.

**What the raters disagree on.** All four of the second rater's flags are the same sentence on two
positions, both moves graded BEST: *"This move is considered the best by the engine."* For `g3`
(`opening-015`) the facts list `Ra2` as the engine's alternative, and for `g5` (`opening-033`) they
list `h3`. The second rater flagged it because the context names a different move as the engine's
choice. The first rater saw the same four rows and wrote that the BEST grade supports the sentence.
Both readings hold up:

- **For the sentence:** the prompt tells the model `Engine assessment of that move: best.` and, since
  #253, no longer names the alternative on BEST. The panel shows the code-written headline *"Best
  move — pushes a pawn"* above the explanation on both positions. Both gaps are inside the 10 cp
  noise that makes a move BEST. On `opening-015` the played move even scored higher than the
  alternative (−1.0% loss).
- **Against it:** the engine's search from the position before the move ranked the alternative
  first. "Considered the best by the engine" claims a ranking, and the facts contradict it.

`DeterministicCoach` never makes this claim, and no validator rule covers it. #248's
`validateBetterMoveRanking` rejects the opposite claim, that the alternative is better.

**What this does not decide.** `ATTACH_MOVE_COACH` stays `false`. Attaching the model is a separate
change and a product decision. Even an uncontested PASS would only clear the Layer 4 bar it needs.
Read the result with these limits:

- **It covers good moves only.** 98 of the 100 audited rows are moves graded BEST, EXCELLENT or GOOD.
  On moves graded INACCURACY or worse, the validator showed 2 of 90 answers. On the other 88 the
  player would see `DeterministicCoach`, so this audit says nothing about how Nano explains a
  mistake. Foundation Models' passing sample had 25 such rows.
- **The verdict turns on one sentence.** Apart from those four rows, neither rater flagged anything.
  The first PASS rests on zero flags, so one flag would have failed it.
- **The model has changed since August.** AICore now serves `nano-v4-full`, not `nano-v3`. Google
  updates it outside the app's release cycle, so a later AICore version can change this result
  without any change on our side.
- **One phone.** A Pixel 10 Pro XL on one AICore build. ML Kit reports FULL as available on it and
  FAST as unavailable; other devices may serve a different model, or none.

## How it was run

- **Device.** Pixel 10 Pro XL (`mustang`), Android 17 (API 37, `CP4A.261205.008.B3`), AICore
  `26.11.12.6` (`ffdf_aicore_20261112.00_RC06`), `com.google.mlkit:genai-prompt:1.0.0-beta5`.
  AICore reported base model **`nano-v4-full`**. On AC power, unlocked, thermal status 0 for every
  row.
- **Route.** `probeAvailableLocalVendors()` found FAST unavailable (`606 FEATURE_NOT_FOUND:
  Feature 645`, as in August) and FULL available, so every row ran `mlkit-aicore-full`. The code
  was not changed to force it.
- **Build.** The debug build of #248's branch at `4449f5f0`, which carries #253's prompt. #248
  merged into `main` as `ae84ea5e` three minutes after the run finished. The source under
  `onDeviceAi/`, `app/`, `chess-core/` and `evals/` is identical in the two commits, so the run
  measures `main`'s prompt and validator. The phone also holds the Play Store release of the app,
  so the bench was built with a local, uncommitted `applicationIdSuffix = ".bench"` and installed
  alongside it. AICore served the suffixed package normally.
- **Facts.** `evals/golden/move-coach-facts-2026-12.json` (SHA-256 `849c69a0…`, with the rounded-loss
  sentences from #252), pushed to the bench's `files/golden/candidates.json`. These are the facts
  the iOS PASS replayed.
- **Three passes over the 100 cases** in one launch (`--ei bench_iterations 3`): 300 rows in 4.5
  minutes, in [`data/gemini-nano-2026-12/results.jsonl`](data/gemini-nano-2026-12/results.jsonl).
  No row hit `ErrorCode 30` (background) or came back empty.
- **`scoreDeviceRun`.** It agrees with the phone's own validator on all 300 rows.
- **Export and review.** `exportAuditPack` drew 100 of the 176 eligible pairs at the default seed. A
  Claude reviewer in a fresh context filled the sheet. It was told to read only `audit-rubric.md`
  and the sheet: not the key, the results or the code. A second reviewer, also in a fresh context,
  filled a clean copy of the sheet under the same rules (see *Second rater* below).

## Validator results, against Foundation Models on the same facts and prompt

Both runs are three passes of the same 100 positions with the same prompt (#253) and validator
(#248), scored on this branch. The deterministic baseline is the same in both: 225 of 300 grounded.

| | Foundation Models (iOS simulator) | **Gemini Nano (Pixel)** |
|---|---|---|
| answers shown | 162 / 297 | **176 / 300** |
| shown per pass | 54 / 55 / 53 | 57 / 62 / 57 |
| distinct positions with a shown answer | 59 | 67 |
| rejected as an echo of the prompt | 127 | 124 |
| explains why the engine's move was better | 8 | 0 (all echo first; see below) |
| guardrail refusals (no answer) | 3 | 0 |
| fluency violations | 46 | 58 |
| time to first text, p50 / p95 | 910 / 1133 ms (no streaming) | **305 / 372 ms** |
| complete, p50 / p95 | 910 / 1133 ms | **649 / 827 ms** |
| shown answer length, median | 99 chars | 113 chars |
| positions with the same text in all 3 passes | 65 | 10 |

The simulator times are host-GPU times, not phone times; Nano's are on the phone. The two runtimes
also sample differently: the iOS bridge fixes temperature at 0.2, and ML Kit gets the request's 0.3.
That may be part of why Nano's three passes rarely repeat word for word.

**Where the answers are shown differs sharply by move class** (rows shown / rows):

| | rows | Foundation Models | Gemini Nano |
|---|---|---|---|
| BEST or BOOK, engine alternative in the facts | 45 | 45 | 45 |
| BEST or BOOK, no alternative | 57 | 55 | 57 |
| EXCELLENT | 54 | 10 | 38 |
| GOOD | 54 | 7 | 34 |
| INACCURACY | 39 | 19 | 1 |
| MISTAKE | 45 | 23 | 1 |
| BLUNDER | 6 | 3 | 0 |

- **On a losing move Nano restates the fact lines, and the echo rule vetoes it.** A typical answer
  is *"Playing b4 dropped your winning chances by 14 percent. The engine preferred e4 instead."*,
  which is the prompt's two fact lines reworded. Of its 88 vetoed answers on those 90 rows, 69 repeat
  both the win-chance line and `The engine preferred X.`, 18 the second line alone and 1 the first.
  Foundation Models names the alternative in the baseline's words (*"e4 was much stronger"*), not
  the fact line's, and 45 of its 89 answers there pass.
- **On EXCELLENT and GOOD moves the reverse holds.** Nano adds the motifs to the loss and passes on
  72 of 108. Foundation Models restates the loss line, often with the `preferred` line, and is vetoed
  on 91.

**August's motif-attribution failure is still in the model, and none of it reaches the player.** In
31 rejected rows (13 positions: 13 INACCURACY, 13 MISTAKE and 5 EXCELLENT rows) Nano gives the engine's
alternative the played move's own motifs, for example *"The engine preferred e4 because it is a pawn
push that helps with center control"* about `f3`. That is the failure the 2026-08 hand read found
(*"e4 … because it develops a piece"*). The echo rule rejects all 31 first. Applied on its own,
`validateBetterMoveAttribution` rejects all 31 as well (checked with a throwaway test against these
rows), so this phrasing is covered twice.

## Blind audit

First rater, by class, after unblinding (model / baseline / tie):

| | rows | model | baseline | tie |
|---|---|---|---|---|
| BEST, engine alternative in the facts | 24 | 23 | 1 | 0 |
| BEST, no alternative | 31 | 27 | 4 | 0 |
| EXCELLENT | 22 | 22 | 0 | 0 |
| GOOD | 21 | 21 | 0 | 0 |
| INACCURACY | 1 | 1 | 0 | 0 |
| MISTAKE | 1 | 1 | 0 | 0 |

- **The model wins by stating listed facts the baseline leaves out.** On BEST, EXCELLENT and GOOD
  moves `DeterministicCoach` states one motif (*"It gains space and opens lines."*). Nano names the
  others in the list, such as center control, a threat or a defence, and on EXCELLENT and GOOD moves
  it states the size of the loss (*"However, it drops your winning chances by two percent."*). The
  first rater reported that on non-BEST rows, the answer stating the loss won wherever only one side
  stated it.
- **The baseline's five wins are answers that repeat themselves.** All are BEST moves: *"That move
  captures a piece on h5. It takes the pawn on h5."*, *"Nh4 is a solid, positional move. It is a
  good move because it is solid and positional."*, and a "material swing" added to a plain capture.
  None is false.
- **No ties.** The first rater broke every pair on small differences and said so; the Foundation
  Models audit's first rater called 45 ties. Read the 95% as "Nano is never worse and usually adds a
  listed fact", not as a large gap in quality.
- **Two near-misses the first rater noted and did not flag.** One is the *"considered the best by
  the engine"* sentence above. The other is a display problem in the sheet: it shows the win-chance
  loss to one decimal, and the prompt rounds the raw value. `opening-066` lost 2.479%, so the prompt
  said 2% and the model "two percent", but the sheet shows `2.5`. Twelve of the 100 rows show an
  `x.5`. Both raters accepted either neighbouring whole number there, so it decided nothing. A
  rater who didn't could flag a correct answer; `AuditHarness` could print two decimals.

### Second rater

The second reviewer filled a clean copy of the sheet, under the same blindness rules. Its brief added
a seven-item checklist of hallucination types, as #253's second brief did, and a note that an `x.5`
loss may round either way. One item asked it to flag "a claim about which move the engine preferred,
ranked higher or considered best that the context contradicts". That item comes from #248's ranking
rule, and it was written after the first rater's notes had raised these four rows. It is the item
behind all four flags.

Its result was 91 model / 9 baseline / 0 tie, with 4 model hallucinations against 0, which fails the
bar. Its sheet is checked in as `audit-review-second-rater.jsonl`.

- **The two raters agree on 96 of the 100 preferences.** The four differences are the flagged rows,
  which the second rater gave to the baseline, as the rubric requires for a false answer.
- **Apart from those four rows, neither rater flagged anything.** Both report checking every
  percentage, verdict word and motif and finding nothing else. The second rater also listed claims it considered and
  cleared: piece names for captures ("takes the pawn on h5"), stock motif phrasings ("gains space and
  opens lines") and "which is why the engine saw it as a mistake".

## To settle it

The disagreement is about one sentence, so a narrow change and a short rerun can settle it:

- **A validator rule.** On a BEST or BOOK move whose request carries a `betterMoveDisplay`, reject a
  claim that the engine ranked the played move first ("considered the best by the engine", "the
  engine's top choice"). The rule would be the mirror of `validateBetterMoveRanking`. Of the 176 shown
  answers in this run, 11 (5 positions) say the engine rated the move best. 9 of them, on 4
  positions, are moves with an alternative in the facts, and only those would be rejected.
- **Then rerun and re-audit.** Three passes take about five minutes on this phone. A new export and
  two raters would give a verdict that does not hinge on this sentence.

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
# ~4.5 minutes; done when files/bench/results.jsonl has 300 lines
adb exec-out run-as io.github.ber4444.chess.bench cat files/bench/results.jsonl \
  > docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/results.jsonl
./gradlew :evals:scoreDeviceRun -Pfile=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/results.jsonl
# the two recorded reviews (first rater PASS, second rater FAIL)
./gradlew :evals:scoreAudit -Pgate=false \
  -Preview=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-review.jsonl \
  -Pkey=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-key.json
./gradlew :evals:scoreAudit -Pgate=false \
  -Preview=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-review-second-rater.jsonl \
  -Pkey=../docs/benchmarks/on-device-ai/data/gemini-nano-2026-12/audit-key.json
```
