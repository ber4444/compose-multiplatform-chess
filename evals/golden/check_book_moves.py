"""Compares each golden case's book move with Stockfish's choice at a fixed depth.

    pip install chess
    python evals/golden/check_book_moves.py --stockfish "$(which stockfish)" > evals/golden/label-review-2026-12.json

Takes about 30 seconds. Fails if a line doesn't replay to its stored position.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import math
from pathlib import Path

import chess
import chess.engine

LIMIT = chess.engine.Limit(depth=18)
WORKERS = 4


def win_percent(cp):
    return 100 / (1 + math.exp(-0.00368208 * cp))


def check(cases, stockfish):
    rows = []
    with chess.engine.SimpleEngine.popen_uci(stockfish) as engine:
        engine.configure({"Threads": 1, "Hash": 64})
        for case in cases:
            board = chess.Board()
            for san in case["movesSan"][:-1]:
                board.push_san(san)
            move = board.parse_san(case["movesSan"][-1])
            if board.fen() != chess.Board(case["fen"]).fen() or move.uci() != case["bestMoveUci"]:
                raise SystemExit(f"{case['id']}: moves don't lead to the stored position")
            top = engine.analyse(board, LIMIT, game=object())
            best = top["pv"][0]
            played = top if best == move else engine.analyse(board, LIMIT, root_moves=[move], game=object())
            engine_cp, book_cp = (i["score"].relative.score(mate_score=10000) for i in (top, played))
            lost = max(0.0, win_percent(engine_cp) - win_percent(book_cp))
            rows.append({"id": case["id"], "book": board.san(move), "engine": board.san(best),
                         "bookCp": book_cp, "engineCp": engine_cp, "winPctLost": round(lost, 1)})
    return rows


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--stockfish", required=True)
    args = parser.parse_args()
    cases = json.loads((Path(__file__).resolve().parent / "candidates.json").read_text())
    with ThreadPoolExecutor(WORKERS) as pool:
        parts = pool.map(lambda k: check(cases[k::WORKERS], args.stockfish), range(WORKERS))
        rows = sorted((row for part in parts for row in part), key=lambda row: row["id"])
    print(json.dumps(rows, indent=1))


if __name__ == "__main__":
    main()
