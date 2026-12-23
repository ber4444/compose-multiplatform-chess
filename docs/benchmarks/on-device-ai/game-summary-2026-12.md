# Game Summary on Android with the validator — 2026-12-22

The Android half of [#231](https://github.com/ber4444/compose-multiplatform-chess/issues/231): the
50-game run from [2026-08](game-summary-2026-08.md), repeated now that `GameSummaryResponseValidator`
exists. **All three gates pass, but nine of the 48 accepted summaries say something false, so passing
the gates is not enough to bring the surface back.** The iOS half has not been run.

Pixel 10 Pro XL, Android 17 (`CP4A.261205.008.B3`), Gemini Nano through ML Kit/AICore
(`mlkit-aicore-full`), one pass.

## The gates

| Gate | Result | |
|---|---|---|
| 0 invented `[move-N]` tags | 0 of 50 | pass |
| at least 90% accepted by the validator | 48 of 50 (96%) | pass |
| p95 latency under 45 s | 3.7 s | pass |

Both rejections were "cited 2 of 3 turning points". The scorer agrees with the phone's own verdict on
all 50 rows, every row reached the model, and no summary was in the first person.

| | August | December |
|---|---|---|
| Rows that reached the model | 43 of 50 | 50 of 50 |
| Cites exactly the code-chosen plies | 37 of 43 (86%) | 48 of 50 (96%) |
| Latency, median / p95 | 11.4 s / 13.2 s | 2.9 s / 3.7 s |

**This does not show that the validator or the prompt improved anything.** AICore changed the model in
between (`nano-v3` in August, `nano-v4-full` in the December coach audit), and the August games no
longer exist, so these are 50 different games.

## What the validator accepts and should not

One reader (Claude, `claude-opus-5-6`, not blind) compared all 50 answers with the facts in their
prompts.

**Eight accepted summaries hand the player's better move to the opponent or the engine.** The facts say
"You played Nd2. The engine preferred Qxd5", and the model writes:

> *"playing [move-23] with Nd2 allowed your opponent to seize a significant advantage by playing Qxd5"*

`Qxd5` is the move the player should have made. The others are games 005, 015, 018, 035, 037, 044 and
048. It is the same error as the second kind in
[#251](https://github.com/ber4444/compose-multiplatform-chess/issues/251) for the Move Coach. The
validator cannot see it, because the move is a real one from the turning point and the sentence also
names the move played.

**One names the wrong piece.** Game 001 calls `Bxe7` *"exchanging your bishop for the rook"*. The piece
on e7 was a knight.

A rule that rejected all nine would leave 39 of 50 accepted (78%), below the 90% gate. The composed
summary has neither problem and is instant.

Not counted: reasons the facts don't give, such as *"missed a chance to develop your pieces"*, and
severity slips, such as calling a mistake a blunder (game 015).

## Before the surface comes back

1. Give the validator a rule for the better move described as the opponent's, tested on these rows.
2. Change the prompt so the model stops writing it. "The engine preferred X" invites it, because the
   engine reads as the opponent.
3. Run iOS. August's Foundation Models result was much worse (18 of 50 cited the right plies).

## Also changed

- The 50 games are checked in as `tools/summary_fixtures.json`, and `:androidApp` stages them into debug
  assets, so a run needs no `run-as` push and can be repeated on the same games.
- `tools/generate_summary_fixtures.py` plays games in parallel (`--jobs`, half the cores by default): 50
  games took 79 s. It also sets Stockfish back to full strength before assessing. Before, the
  assessment ran at whichever playing strength moved last.
- The 10–20% branch of the prompt says "a significant advantage", not "a significant positional or
  material advantage". This run includes that change.

## Reproducing

Unlock the phone and keep it awake (`adb shell svc power stayon true`; restore it with `false`). Then,
with a debug build installed:

```bash
adb shell am start -S -W -n io.github.ber4444.chess/com.example.myapplication.MainActivity --ei bench_summary_iterations 1
```

```bash
adb exec-out run-as io.github.ber4444.chess cat files/bench/summary.jsonl > build/bench/summary-android.jsonl
```

```bash
./gradlew :evals:scoreDeviceRun -Psurface=summary -Pfile=../build/bench/summary-android.jsonl
```

This run's rows are in [`data/game-summary-2026-12/results-android.jsonl`](data/game-summary-2026-12/results-android.jsonl).
