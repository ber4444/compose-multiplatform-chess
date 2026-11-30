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

- `move-coach-facts-2026-11.json` — Stockfish 19 on an M4 Mac, `EngineDifficulty.HARD` budget,
  side-aware `MoveAssessor`. Regenerate with
  `CHESS_EXPORT_GOLDEN_FACTS=$PWD/evals/golden/move-coach-facts-2026-11.json ./gradlew :app:desktopTest --tests "*GoldenFactsExport*"`.
- `move-coach-facts-2026-08.json` — the file the 2026-08-15 Pixel and iOS runs replayed (Pixel
  `sf_17`). Kept so later runs can be compared with those on identical prompts, but **its move
  classes are wrong for every Black move**: it predates the side-aware assessment, and all 41 Black
  rows are graded BEST, including moves that lose 17–26% of the mover's winning chances. Use the
  2026-11 file for any quality verdict.
