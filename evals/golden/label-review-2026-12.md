# Golden-set label review, 2026-12-23

Checks the labels in [`candidates.json`](candidates.json) for
[#234](https://github.com/ber4444/compose-multiplatform-chess/issues/234). Reviewer:
`claude-opus-5-6`, using Stockfish and the repo's own scorer. No person has checked it.

## Moves: valid, but not "best"

- All 100 move sequences replay legally to the stored position, and `bestMoveUci` is the next move
  of the opening line each time.
- **`bestMoveUci` is the book move, not the best move.** It is Stockfish 19's first choice in
  14 of 100 cases (depth 18, one thread). The name is kept because the device benches and recorded
  runs read it.
- 36 of the moves lose at least 5% of the mover's winning chances and 14 lose at least 10%. The worst are
  `opening-058` (Rh3, 28%), `opening-064` (g5, 26%), `opening-013` (g4, 21%). That suits a coach, which has to
  explain weak moves too. No scorer treats this move as the right answer: Move Coach facts come from
  a separate Stockfish assessment.

Per-case results: [`label-review-2026-12.json`](label-review-2026-12.json), from
[`check_book_moves.py`](check_book_moves.py).

## Openings: one family

All 100 cases are ECO A00 (irregular openings), so they can't show whether the retriever tells
openings apart. [`openings-by-family.json`](openings-by-family.json) now covers that: 100 ECO codes,
20 from each volume, each continued two moves past the book. A test feeds both sets to a retriever
that always answers "A00". It passes every candidate and fails the family set.

## Concepts: relabelled from the board

The original labels were generic: 97 of 100 cases expected `development` and 92 expected `center`,
including `1. a3`, which shows neither. The passages the server retrieved supported 93 of the 200.
Two separate faults were behind the other 107.

**The labels were wrong.** [`label_concepts.py`](label_concepts.py) now derives them from the
position, by the four rules in its header. It never reads the server's passages, so a label the
corpus can't support stays visible.

- 86 labels described something the board doesn't show and were removed: `development` 41,
  `center` 39, `pawn tension` 3, and `counterplay` 3 (dropped, because no board fact defines it).
- 41 were missing and were added: `pawn tension` 28, `center` 7, `king safety` 3, `development` 3.
- 74 of 100 cases changed. 20 quiet lines such as `1. a3` now expect no concept.
- `openings-by-family.json` is labelled the same way.

**Retrieval couldn't reach the concept notes.** The explainer searched with move tokens only, and
only the "Central control" note contains any. `OpeningThemes` now adds the themes the moves show,
and retrieval keeps two slots for concept notes instead of one.

Concepts supported by the retrieved passages, on the corrected labels:

| Set | Before the retrieval change | After |
|---|---:|---:|
| `candidates.json` (A00) | 61 of 155 | 154 of 155 |
| `openings-by-family.json` (A-E) | 126 of 299 | 246 of 299 |

The 53 still unsupported in the family set are `king safety` 18, `development` 14, `center` 11 and
`pawn tension` 10. Those lines show more themes than there are free slots, or show them after the 12
plies the query reads.

What this doesn't show: the labels and `OpeningThemes` look for the same four themes, so the counts
measure whether the right note is retrieved, not whether the answer explains it well. The notes are
general, not about the specific opening. No provider-written answers have been scored since the
change.
