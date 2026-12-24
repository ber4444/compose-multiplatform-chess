"""Builds openings-by-family.json: 100 openings, 20 from each ECO volume (A-E).

candidates.json is all A00, so it cannot tell a retriever that identifies openings from one
that always answers "A00". This set can. Each case is a book line, one per ECO code, followed
by two moves that leave the book, so the retriever has to find the longest book prefix rather
than match a stored line exactly.

    pip install chess
    python evals/golden/build_openings_by_family.py --stockfish "$(which stockfish)"

The labels come from the same Lichess table the retriever indexes, so this checks
identification, not whether Lichess classified the line correctly.
"""
import argparse
import csv
import json
from pathlib import Path
import re

import chess
import chess.engine

HERE = Path(__file__).resolve().parent
CORPUS = HERE.parents[1] / "server" / "corpus"
PER_VOLUME = 20
LIMIT = chess.engine.Limit(nodes=20_000)


def book_lines():
    for volume in "abcde":
        with open(CORPUS / f"{volume}.tsv", newline="") as f:
            for row in csv.DictReader(f, delimiter="\t"):
                board, line = chess.Board(), []
                for san in re.sub(r"\d+\.+", " ", row["pgn"]).split():
                    line.append(board.push_san(san).uci())
                yield row["eco"], tuple(line)


def leave_book(line, book, engine):
    """The line plus two engine moves, the first of which is in no book line."""
    board = chess.Board()
    for uci in line:
        board.push_uci(uci)
    in_book = {other[len(line)] for other in book if len(other) > len(line) and other[:len(line)] == line}
    options = [m for m in board.legal_moves if m.uci() not in in_book]
    if not options:
        return None
    first = engine.play(board, LIMIT, root_moves=options, game=object()).move
    board.push(first)
    if board.is_game_over():
        return None
    second = engine.play(board, LIMIT, game=object()).move
    return [*line, first.uci(), second.uci()]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--stockfish", required=True)
    args = parser.parse_args()
    rows = list(book_lines())
    book = {line for _, line in rows}
    longest = {}
    for eco, line in rows:
        if len(line) > len(longest.get(eco, ())):
            longest[eco] = line
    cases = []
    with chess.engine.SimpleEngine.popen_uci(args.stockfish) as engine:
        engine.configure({"Threads": 1, "Hash": 16})
        for volume in "ABCDE":
            codes = sorted(e for e in longest if e[0] == volume)
            for k in range(PER_VOLUME):
                eco = codes[k * len(codes) // PER_VOLUME]
                moves = leave_book(longest[eco], book, engine)
                if moves is None:
                    raise SystemExit(f"{eco}: no way out of book")
                board, san = chess.Board(), []
                for uci in moves:
                    fen = board.fen()
                    move = chess.Move.from_uci(uci)
                    san.append(board.san(move))
                    board.push(move)
                cases.append({"id": f"family-{eco.lower()}", "fen": fen, "bestMoveUci": moves[-1],
                              "tags": ["opening"], "eco": eco, "movesSan": san})
    (HERE / "openings-by-family.json").write_text(json.dumps(cases, indent=2) + "\n")


if __name__ == "__main__":
    main()
