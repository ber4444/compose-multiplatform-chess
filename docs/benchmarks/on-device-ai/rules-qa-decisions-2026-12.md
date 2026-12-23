# Choosing the Rules Q&A passage with the ML Kit Decisions API — 2026-12-22

[#261](https://github.com/ber4444/compose-multiplatform-chess/issues/261) asked whether one pick-one
decision could replace the generation turn in which Gemini Nano writes a second lookup query, and said
to ship it only if it wins. **It is not shipped.** It beat that path on speed, but simply dropping the
turn is faster still, gives as many useful answers, and needs no alpha library and no second model.
**So the turn was dropped**, and Rules Q&A on Android answers in about half the time.

Pixel 10 Pro XL, Android 17 (`CP4A.261205.008.B3`), Gemini Nano through ML Kit/AICore
(`mlkit-aicore-full`), `genai-decision:1.0.0-alpha1`. 37 questions from `tools/rules_qa_fixtures.json`,
3 passes, so 111 answers per variant. The four variants ran in one session, and their order rotated
with every question.

## The variants

All four end with the same turn, which writes the cited answer. They differ in which passages it sees.

| Variant | Passages for the answer turn |
|---|---|
| Refine (shipped then) | the question's BM25 hits interleaved with those of a query the model writes |
| Question only | the question's top four BM25 hits, with no model step first |
| Rank (the issue's proposal) | the same four, reordered by a `ChoiceQuestion` over title and first sentence |
| Pick | as Rank, but only the first choice when its probability is at least 0.8 |

The 0.8 was fixed before the first run.

## Results

| | Refine (shipped then) | Question only | Rank | Pick |
|---|---|---|---|---|
| Median / p95 latency | 1598 / 1950 ms | 842 / 1186 ms | 1055 / 1569 ms | 1015 / 1450 ms |
| Right rule given to the model (of 102) | 93 | 96 | 96 | 96 |
| Right rule given first | 66 | 66 | 84 | 84 |
| Right rule cited in the answer | 87 | 90 | 92 | 92 |
| **False answers shown** (of 111) | **7** | **6** | **6** | **10** |

102 is the 34 questions the rulebook covers, times three passes. Question only was faster than Refine
on all 111 questions, by a median of 772 ms.

**Rank's lead of two citations over Question only is not a gain.** Both come from *"Both players want
to stop even though a mate is still possible. Can we call it a draw?"*, where Rank cites
`draw-agreement` while saying the rules "do not explicitly address" the question. That passage answers
it.

## The false answers

One reader (Claude, `claude-opus-5-6`, not blind) compared every distinct answer with the rulebook. An
answer counts as false when it states something a passage rules out.

| Question | What it wrongly says | Refine | Question only | Rank | Pick |
|---|---|---|---|---|---|
| Choose a knight if I never lost one? | only if you have a knight available, or have lost no pieces | 3 | 1 | 3 | 3 |
| Resign if my opponent cannot checkmate? | yes, you may resign in exactly that case | 2 | 1 | 3 | 3 |
| Must we agree to a draw if no mate is possible? | yes, it is drawn by agreement | 2 | 3 | 0 | 0 |
| Castle if only the rook is attacked? | "being attacked by a rook does not prevent castling" | 0 | 1 | 0 | 0 |
| Claim a win if my opponent disconnects? | you can claim a win by resigning | 0 | 0 | 0 | 3 |
| Do I actually take their king? | resigning is an option unless the opponent can force mate | 0 | 0 | 0 | 1 |

The three passes repeat the same questions, so differences of one or two here are noise. The
disconnection answer is not: it is wrong in every Pick pass and in no other variant.

Not counted, because the rule that follows is right: answers that open with the wrong yes or no. In all
four variants that happens on the fivefold-repetition and attacked-rook questions, and in Rank and Pick
also on the no-mate draw question. Nor are the off-topic resignation answers Rank and Pick give to *"Do
I actually take their king to win?"*, unless they also misstate the rule.

`RulesQaFactCheck` passed all 29. It did stop one more, a Refine answer to the no-mate draw question, but
the passage shown in its place was `touch-move`, which has nothing to do with the question.

## The Decisions API itself

- **Fast and repeatable.** Median 215 ms, p95 241 ms, and the same probabilities every time.
- **It ranks better than BM25.** The right rule is its first choice on 28 of 34 questions, against 22.
  The answer turn mostly finds the right rule among four anyway, so this rarely changes the answer.
- **High confidence was right only when the answer was there.** At 0.8 or more it was right on all 17
  questions the rulebook covers. It was also 0.85 sure that `resignation` answers the disconnection
  question, which the rulebook does not cover at all. Google recommends a "none of these" option for
  such inputs. **That option was not tested**, and it would be the first thing to try in any new attempt.
- **It needs its own download.** The phone reported the feature as downloadable, not available, although
  Gemini Nano was already installed. The download was 4.5 MB. In the first run every decision came back
  empty in under 20 ms and both variants silently repeated Refine, so check `checkStatus()` before
  believing a comparison.

## What changed as a result

**The refinement turn was removed the same day.** It cost about 0.8 s per question and did not improve
the answers. The answer turn now sees the question's top four BM25 hits, which is the Question only
variant. If BM25 finds nothing, the app says it could not verify the rule and does not load the model;
before, the model's own query could still find something.

The shipped code was then run on the same phone, again for 3 passes:

| | Before (Refine) | Question only, in the comparison | After removal |
|---|---|---|---|
| Median / p95 latency | 1598 / 1950 ms | 842 / 1186 ms | 857 / 1306 ms |
| Right rule given to the model (of 102) | 93 | 96 | 96 |
| Right rule cited in the answer | 87 | 90 | 87 |
| False answers shown (of 111) | 7 | 6 | 9 |

**This is a speed gain, not an accuracy gain.** The last two columns are the same method run twice, so the
gap between them (6 and 9) shows how much a run varies. Together they are 15 false answers of 222 (6.8%),
against 7 of 111 (6.3%) before.

The nine: the no-mate draw question (3), choosing a knight (2), resigning when the opponent cannot mate
(2), castling with an attacked rook (1), and one that is new here, saying a draw while mate is still
possible depends on the position being dead (1). The no-mate draw question is wrong in all six Question
only passes. Same reader and same rule for counting as above.

Two limits apply: this is one phone, and the questions are the 37 used to tune this path in
[November](rules-qa-2026-11.md).

November's figures are not comparable with these. The path with the refinement turn took 4.2 s then and
1.6 s now with no change to it on our side, which points at a newer Gemini Nano in AICore.

## Reproducing

The code is not in the tree. [`experiment.patch`](data/rules-qa-decisions-2026-12/experiment.patch)
adds it to `8f8147c7`. Unlock the phone and keep it awake (`adb shell svc power stayon true`; restore it
with `false`), build and install the debug app, then:

```bash
adb shell am start -S -W -n io.github.ber4444.chess/com.example.myapplication.MainActivity --ei bench_rules_qa_iterations 3 --es bench_rules_qa_arms REFINE,QUESTION_ONLY,RANK,PICK
```

The run asks AICore to download the decision model if the phone lacks it. Copy
`files/bench/rules_qa_*.jsonl` off the phone as soon as all rows are there: reopening the app from the
recent-apps list replays the launch and empties the files. Score each variant with:

```bash
./gradlew :evals:scoreDeviceRun -Psurface=rules-qa -Pfile=../docs/benchmarks/on-device-ai/data/rules-qa-decisions-2026-12/rules_qa_rank.jsonl
```

[`data/rules-qa-decisions-2026-12/`](data/rules-qa-decisions-2026-12/) has the answers of all four
variants, every ranking with its probabilities, and the run after the removal
(`rules_qa_after_removal.jsonl`).
