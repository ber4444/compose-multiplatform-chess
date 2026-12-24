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

## Concepts: generic, and still open

- 97 of 100 cases expect `development` and 92 expect `center`, so these labels barely distinguish one
  case from another.
- The passages the server retrieves support 93 of the 200 expected concepts. The other 107 are
  `development` (97), `king safety` (4), `pawn tension` (3) and `counterplay` (3).
- The `deployed-cloud` row already requires only supported concepts. The local template rows build
  their passages from these labels, so they test plumbing and not chess knowledge.

The concept labels are not corrected here. Until they are, don't quote a concept score as a measure
of coaching quality.
