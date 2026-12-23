# Game Summary with the validator, Android and iOS — 2026-12-22

[#231](https://github.com/ber4444/compose-multiplatform-chess/issues/231): the 50-game run from
[2026-08](game-summary-2026-08.md), repeated on both platforms now that `GameSummaryResponseValidator`
exists. **Both pass all three gates, but 9 of the 48 accepted Android summaries and 15 of the 48
accepted iOS ones say something false, so passing the gates is not enough to bring the surface back.**

One pass each, on the same 50 games and the same prompt:

- **Android:** Pixel 10 Pro XL, Android 17 (`CP4A.261205.008.B3`), Gemini Nano through ML Kit/AICore
  (`mlkit-aicore-full`).
- **iOS:** Foundation Models in the iOS 27.0 simulator (`24A434`, iPhone 18 Pro Max) on an Apple Silicon
  Mac with macOS 27.2.1. The model is Apple's, so the text counts. **The latency is the Mac's and says
  nothing exact about an iPhone.**

## The gates

| Gate | Android | iOS (simulator) |
|---|---|---|
| 0 invented `[move-N]` tags | 0 of 50, pass | 0 of 50, pass |
| at least 90% accepted by the validator | 48 of 50 (96%), pass | 48 of 50 (96%), pass |
| p95 latency under 45 s | 3.7 s, pass | 4.8 s, pass on the Mac |

All four rejections were "cited 2 of 3 turning points". The scorer agrees with the device's own verdict
on all 100 rows, every row reached the model, and no summary was in the first person.

| | Android, August | Android, December | iOS, August | iOS, December |
|---|---|---|---|---|
| Rows that reached the model | 43 of 50 | 50 of 50 | 50 of 50 | 50 of 50 |
| Cites exactly the code-chosen plies | 37 of 43 (86%) | 48 of 50 (96%) | 18 of 50 (36%) | 48 of 50 (96%) |
| Invented a tag | 0 | 0 | 2 | 0 |
| First person | 0 | 0 | 26 | 0 |
| Latency, median / p95 | 11.4 s / 13.2 s | 2.9 s / 3.7 s | 1.4 s / 2.2 s | 3.2 s / 4.8 s |

**This does not show what caused the improvement.** AICore changed the model in between (`nano-v3` in
August, `nano-v4-full` in the December coach audit), the prompt and the OS versions changed too, and the
August games no longer exist, so these are 50 different games.

## What the validator accepts and should not

One reader (Claude, `claude-opus-5-6`, not blind) compared all 100 answers with the facts in their
prompts.

| False claim in an accepted summary | Android | iOS |
|---|---|---|
| gives the player's better move to the opponent or the engine | 8 | 12 |
| another false statement | 1 | 3 |
| **Total** | **9 of 48** | **15 of 48** |

### Android

**Eight hand the player's better move to the opponent or the engine.** The facts say "You played Nd2. The
engine preferred Qxd5", and the model writes:

> *"playing [move-23] with Nd2 allowed your opponent to seize a significant advantage by playing Qxd5"*

`Qxd5` is the move the player should have made. The others are games 005, 015, 018, 035, 037, 044 and
048. It is the same error as the second kind in
[#251](https://github.com/ber4444/compose-multiplatform-chess/issues/251) for the Move Coach. The
validator cannot see it, because the move is a real one from the turning point and the sentence also
names the move played.

**One names the wrong piece.** Game 001 calls `Bxe7` *"exchanging your bishop for the rook"*. The piece
on e7 was a knight.

### iOS

**The same error, more often:** games 004, 012, 013, 017, 018, 027, 028, 033, 034, 035, 044 and 048. Game
028 does it twice in one sentence, about two moves the player should have made:

> *"The first mistake at [move-15] with f3 allowed cxb7, the second at [move-25] with a3 led to exf4"*

The other three:

- Game 030 calls the better move the mistake: *"the inaccuracy Rxf1 missed the powerful Rxf1"*. The
  player had played `Qh4`.
- Game 040 calls `Bxg5` a *"recapture"*. Black's bishop had just moved to g5 and captured nothing.
- Game 050 says a blunder *"cost you the game"*. The game was unfinished.

The tone is also off: 40 of the 48 open with praise such as *"You're doing great"*, whatever the player
did.

### What this means for the gate

A rule that rejected all of these would leave 39 of 50 accepted on Android (78%) and 33 of 50 on iOS
(66%), both below the 90% gate. The composed summary has none of these problems and is instant.

Not counted: reasons the facts don't give, such as *"missed a chance to develop your pieces"*, and
severity slips, such as calling a mistake a blunder (game 015).

## Before the surface comes back

1. Give the validator a rule for the better move described as the opponent's, tested on these rows.
2. Change the prompt so the model stops writing it. "The engine preferred X" invites it, because the
   engine reads as the opponent.
3. Rerun both platforms, and time iOS on a real iPhone.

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

iOS, in a booted iOS 27 simulator with the Debug app installed (Foundation Models fails on the iOS 26.5
simulator under macOS 27). Copy the games in, then launch:

```bash
cp tools/summary_fixtures.json "$(xcrun simctl get_app_container booted io.github.ber4444.chess.ios data)/Documents/golden/summary-fixtures.json"
```

```bash
SIMCTL_CHILD_BENCHMARK_MODE=1 SIMCTL_CHILD_BENCHMARK_SUITE=summary xcrun simctl launch booted io.github.ber4444.chess.ios
```

Create `Documents/golden` first if it is missing. The rows land in `Documents/summary_results.jsonl`, and
the same scorer reads them.

The rows of both runs are in [`data/game-summary-2026-12/`](data/game-summary-2026-12/).
