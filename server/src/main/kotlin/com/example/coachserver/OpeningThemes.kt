package com.example.coachserver

/**
 * Search terms for the concept notes in `corpus/concepts.md` that an opening's own moves call for.
 *
 * The explainer's query was SAN tokens alone. Only the "Central control" note contains any (e4, d4,
 * e5, d5), so the development, king safety and pawn tension notes could never be retrieved, even
 * for a game that had castled.
 *
 * Each term matches one note only: "center" would also match "King safety", which mentions it.
 */
internal object OpeningThemes {
    fun terms(movesSan: List<String>): List<String> = buildList {
        if (movesSan.any { it[0] == 'N' || it[0] == 'B' }) add("development")
        if (movesSan.any { it[0] == 'O' || it[0] == 'K' || it.last() in "+#" }) add("castling")
        // A push onto a central square is already a query token; a capture ("exd4") is not.
        movesSan.filter(CENTRAL_CAPTURE::matches).mapTo(this) { it.substringAfter('x').take(2) }
        if (hasPawnTension(movesSan)) add("tension")
    }

    /** Whether opposing pawns attack each other after [movesSan]. SAN is enough to track pawns. */
    private fun hasPawnTension(movesSan: List<String>): Boolean {
        val white = ('a'..'h').mapTo(mutableSetOf()) { it to 2 }
        val black = ('a'..'h').mapTo(mutableSetOf()) { it to 7 }
        movesSan.forEachIndexed { ply, san ->
            val square = SQUARE.findAll(san).lastOrNull()?.value ?: return@forEachIndexed // castling
            val target = square[0] to square[1].digitToInt()
            val whiteMoves = ply % 2 == 0
            val (own, other) = if (whiteMoves) white to black else black to white
            val back = if (whiteMoves) -1 else 1
            val behind = target.first to target.second + back
            val pawnMove = san[0] in 'a'..'h'
            // En passant is the one capture whose victim is not on the target square.
            if ('x' in san && !other.remove(target) && pawnMove && target.second == (if (whiteMoves) 6 else 3)) {
                other.remove(behind)
            }
            if (!pawnMove) return@forEachIndexed
            if ('x' in san) {
                own.remove(san[0] to behind.second)
            } else if (!own.remove(behind)) {
                own.remove(target.first to target.second + 2 * back)
            }
            if ('=' !in san) own.add(target)
        }
        return white.any { (file, rank) -> (file - 1 to rank + 1) in black || (file + 1 to rank + 1) in black }
    }

    private val CENTRAL_CAPTURE = Regex("[a-h]x[de][45][+#]?")
    private val SQUARE = Regex("[a-h][1-8]")
}
