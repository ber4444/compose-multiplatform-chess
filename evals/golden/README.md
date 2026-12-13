# Golden-set candidates

`candidates.json` contains 100 semantically distinct positions generated from the checked-in Lichess
opening lines. Each FEN is the position immediately before `bestMoveUci`; tests reject duplicate
FEN/best-move/opening-line tuples. They remain candidates: the repository owner must hand-check and
correct best-move or concept labels before treating the scorecard as article-grade evidence. The eval
task is useful before that review, but it does not replace it.

## Move Coach facts

`move-coach-facts-*.json` are the golden set assessed once by Stockfish, in the pre-assessed shape
that `GoldenFixtures.load` replays (`app/src/commonMain/.../bench/GoldenFixtures.kt`). Pushing one to
a device (or passing it to a bench driver) makes every model see the same prompt, with no engine
variance between platforms.

- `move-coach-facts-2026-12.json` — the current file. Stockfish 19 on an M4 Mac,
  `EngineDifficulty.HARD` budget, side-aware `MoveAssessor`, and the #222 motif rules: a move is
  credited only with pins and skewers it created, and `hangs-piece` is dropped from moves graded
  GOOD or better. Fourteen of its deterministic sentences were exported with the win-chance loss
  truncated (13.98 as "13%") and were rewritten on 2026-12-12 to the rounded figure
  `DeterministicCoach` prints since #241, so a replayed prompt's fact line and its baseline sentence
  agree; the assessments are unchanged. Runs recorded before that carry the truncated sentences in
  their own rows. Regenerate into a new dated file, so the runs that replayed this one stay
  reproducible:
  `CHESS_EXPORT_GOLDEN_FACTS=$PWD/evals/golden/move-coach-facts-<yyyy-mm>.json ./gradlew :app:desktopTest --tests "*GoldenFactsExport*"`.
- `move-coach-facts-2026-11.json` — the file the #220 Foundation Models audit replayed
  (`evals/audits/history.jsonl`). Kept so that audit can be rerun on identical prompts, but **its
  pin and hangs-piece facts are wrong**: 8 of its 9 `pin` rows name a pin that was already on the
  board before the move (b5, a4 and e4 are explained as "Your bishop on b2 pins the pawn on g7 against
  the rook on h8."), and 6 moves graded GOOD or better carry `hangs-piece`.
- `move-coach-facts-2026-08.json` — the file the 2026-08-15 Pixel and iOS runs replayed (Pixel
  `sf_17`). Kept so later runs can be compared with those on identical prompts, but **its move
  classes are wrong for every Black move**: it predates the side-aware assessment, and all 41 Black
  rows are graded BEST, including moves that lose 17–26% of the mover's winning chances. Use the
  newest file for any quality verdict.

**A regenerated file differs from the last one by more than the code change.** Each case gets two
1 s searches, and a 1 s search doesn't repeat. The 2026-12 export used the same Stockfish install
and the same scoring code as 2026-11, yet 27 of 100 move classes and 30 better moves differ (median
win-chance change 0.7 points, max 3.2). Only the motif changes come from #222: 12 rows, pins 9 → 1,
`hangs-piece` 13 → 7, and `threatens` on two rows where a standing pin used to suppress it. So
compare a model with the baseline on one facts file, and don't read a change between two audits
on different files as a change in the model.
