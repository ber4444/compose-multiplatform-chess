# Golden-set candidates

`candidates.json` contains 100 semantically distinct positions generated from the checked-in Lichess
opening lines. Each FEN is the position immediately before `bestMoveUci`; tests reject duplicate
FEN/best-move/opening-line tuples. `bestMoveUci` is the book move, which is
often not the engine's best. `expectedConcepts` is what the board shows, derived by
[`label_concepts.py`](label_concepts.py) without looking at the server's passages. Both labels were
reviewed on 2026-12-23: see the [label review](label-review-2026-12.md). `tags` still holds the
original generated values, because recorded device runs carry them.

## Openings by family

`openings-by-family.json` holds 100 openings, 20 from each ECO volume, each continued two moves past
the book. Only the `book-retrieval-families` row reads it. The device benches still use
`candidates.json`. [`build_openings_by_family.py`](build_openings_by_family.py) regenerates it; run
`label_concepts.py` afterwards to put its concept labels back.

## Move Coach facts

`move-coach-facts-*.json` are the golden set assessed once by Stockfish, in the pre-assessed shape
that `GoldenFixtures.load` replays (`app/src/commonMain/.../bench/GoldenFixtures.kt`). Pushing one to
a device (or passing it to a bench driver) makes every model see the same prompt, with no engine
variance between platforms.

- `move-coach-facts-2026-12.json` — the current file. Stockfish 19 on an M4 Mac,
  `EngineDifficulty.HARD` budget, side-aware `MoveAssessor`, and the #222 motif rules: a move is
  credited only with pins and skewers it created, and `hangs-piece` is dropped from moves graded
  GOOD or better. Exported before the export became deterministic, so it can't be regenerated
  byte for byte (see [Regenerating](#regenerating-a-facts-file)). It was also exported before #241,
  when `DeterministicCoach` truncated the quoted win-chance loss. Its 14 sentences that differ have
  since been rewritten to the rounded figure, as #241 did for the 2026-11 file, so a replayed
  prompt's fact line and baseline sentence agree. The assessments are unchanged. Runs recorded
  before the rewrite, including the 2026-12-12 Foundation Models audit, saw the truncated
  sentences.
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

Compare a model with the baseline on one facts file, and don't read a change between two audits on
different files as a change in the model.

### Regenerating a facts file

Regenerate into a new dated file, so the runs that replayed the old one stay reproducible:

```
CHESS_EXPORT_GOLDEN_FACTS=$PWD/evals/golden/move-coach-facts-<yyyy-mm>.json \
  ./gradlew :app:desktopTest --tests "*GoldenFactsExport*" --rerun
```

`--rerun` is there because Gradle doesn't treat the variable as an input: without it, a second
export after an unchanged build is skipped as up to date.

**The export is deterministic.** The same code and the same Stockfish build write the same bytes, so
a new file differs from the last one only where the code changed. `GoldenFactsExport` searches with
`FixedNodeStockfish` (`app/src/desktopTest/.../bench/`), a test-only engine that runs every search
as `go nodes 500000` with `Threads 1`, `Hash 16` and `Skill Level 20`, after a `ucinewgame` that
clears the hash table, so a case's facts don't depend on the cases searched before it. Nothing in
that search depends on the clock, so a busy machine makes the export slower (about 4 minutes idle)
but not different. Two consecutive exports on 2026-12-12 were byte-identical (SHA-256
`dba9c6e2…72be`). That was checked on one M4 only; another machine with the same Stockfish build
should match, but nobody has compared one. The app and the Android and iOS bench runners still
search by time; only the export changed.

**The node budget** stands in for the 1 s `EngineDifficulty.HARD` search the export used before. On
an idle M4, a single-thread Stockfish 19 search of 1 s reaches a median of 491k nodes over the 100
golden positions (max 574k), so 500,000. Changing the budget moves about a fifth of the classes:
exports at 250k and 1M nodes differ from the 500k one on 23 and 19 classes. So a file exported at
another budget (`CHESS_EXPORT_GOLDEN_NODES` overrides it, for recalibrating) or with another
Stockfish version is not comparable with the others; record both with each new file.

**The files so far were assessed with a 1 s `movetime` and can't be regenerated** (2026-08 on a
Pixel, 2026-11 and 2026-12 by this export on an M4). How far a timed search gets depends on how busy
the machine is. The 2026-12 export used the same Stockfish install and the same scoring code as
2026-11, yet 27 of 100 move classes and 30 better moves differ (median win-chance change 0.7 points,
max 3.2). Only the motif changes come from #222: 12 rows, pins 9 → 1, `hangs-piece` 13 → 7, and
`threatens` on two rows where a standing pin used to suppress it. The first deterministic file will
differ from 2026-12 by as much with no code change: at 500k nodes, 29 classes and 25 better moves
(and one `hangs-piece`, on the row whose class fell below GOOD). The timed files sit no closer to
any fixed budget: 250k, 500k and 1M nodes differ from 2026-11 on 22, 27 and 28 classes, and from
2026-12 on 35, 29 and 33.
