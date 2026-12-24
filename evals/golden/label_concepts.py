"""Derives each golden case's `expectedConcepts` from the board, never from the server's passages.

    pip install chess
    python evals/golden/label_concepts.py          # rewrite the labels in both files
    python evals/golden/label_concepts.py --check  # fail if a stored label disagrees

A concept is expected when the line shows it, after its last move:

- development: a knight or bishop stands off its starting squares
- center: a pawn moved to d4, e4, d5 or e5 during the line
- king safety: a side castled, moved its king or was checked during the line
- pawn tension: two opposing pawns attack each other

A line that shows none of them (1. a3) gets an empty list.
"""
import json
from pathlib import Path
import sys

import chess

FILES = [Path(__file__).resolve().parent / name for name in ("candidates.json", "openings-by-family.json")]
CENTER = {chess.D4, chess.E4, chess.D5, chess.E5}


def concepts(moves_san):
    board, start = chess.Board(), chess.Board()
    center = king = False
    for san in moves_san:
        move = board.parse_san(san)
        piece = board.piece_type_at(move.from_square)
        center |= piece == chess.PAWN and move.to_square in CENTER
        board.push(move)
        king |= piece == chess.KING or board.is_check()
    developed = any(
        board.pieces(piece, color) - start.pieces(piece, color)
        for piece in (chess.KNIGHT, chess.BISHOP)
        for color in chess.COLORS
    )
    tension = any(
        board.attacks(square) & board.pieces(chess.PAWN, chess.BLACK)
        for square in board.pieces(chess.PAWN, chess.WHITE)
    )
    found = {"development": developed, "center": center, "king safety": king, "pawn tension": tension}
    return [name for name, present in found.items() if present]


def main():
    stale = []
    for path in FILES:
        cases = json.loads(path.read_text())
        for case in cases:
            expected = concepts(case["movesSan"])
            if case.get("expectedConcepts") != expected:
                stale.append(case["id"])
                case["expectedConcepts"] = expected
        if "--check" not in sys.argv:
            path.write_text(json.dumps(cases, indent=2, ensure_ascii=False) + "\n")
    if "--check" in sys.argv:
        sys.exit(f"stale labels: {', '.join(stale)}" if stale else 0)
    print(f"relabelled {len(stale)} cases")


if __name__ == "__main__":
    main()
