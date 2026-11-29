package com.example.coachserver

import com.example.coachapi.Passage
import java.nio.file.Path

/**
 * Independent book-only reference. Production uses [InMemoryPassageRepository] for both book and
 * lexical retrieval; the Docker-backed grounding suite checks this reference and production
 * against the historical SQL book tier. Keeping this small index separate makes that comparison
 * independent of the live implementation.
 */
class CorpusBookIndex(entries: List<SeedMain.CorpusEntry>) {

    /**
     * Book rows only (a passage with no move sequence — a concept note — is reachable in production
     * through the lexical tier), longest first. The ordering mirrors the SQL's
     * `ORDER BY length(moves) DESC`: 1.e4 alone is the King's Pawn Game, but 1.e4 c5 is the
     * Sicilian, and the deeper line has to win.
     */
    private val book: List<BookRow> = entries
        .mapNotNull { entry ->
            val moves = entry.moves?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            BookRow(moves = moves, eco = entry.eco, passage = entry.passage)
        }
        .sortedByDescending { it.moves.length }

    /**
     * Longest matching book line for [movesSan], or `null` when nothing matches (an empty move
     * list, or a corpus whose `moves` column was never populated — see the seeding note in
     * CLAUDE.md § Cloud retrieval).
     */
    fun resolve(movesSan: List<String>): Match? {
        val normalized = MoveSequence.normalizeSan(movesSan)
        if (normalized.isEmpty()) return null
        val row = book.firstOrNull { normalized == it.moves || normalized.startsWith("${it.moves} ") }
            ?: return null
        return Match(eco = row.eco, passage = row.passage, matchedMoves = row.moves)
    }

    /**
     * Book passages for [movesSan] at the resolved line only.
     *
     * A shorter matching row describes an ancestor, not the current line. Returning it alongside
     * the deepest match caused the composers to dilute a line-specific answer with family prose.
     */
    fun retrieve(movesSan: List<String>, limit: Int): List<Passage> {
        val normalized = MoveSequence.normalizeSan(movesSan)
        if (normalized.isEmpty()) return emptyList()
        val matchedMoves = book.firstOrNull { normalized == it.moves || normalized.startsWith("${it.moves} ") }
            ?.moves
            ?: return emptyList()
        return book.asSequence()
            .filter { it.moves == matchedMoves }
            .map(BookRow::passage)
            .distinctBy(Passage::sourceId)
            .sortedBy(Passage::sourceId)
            .take(limit)
            .toList()
    }

    data class Match(val eco: String?, val passage: Passage, val matchedMoves: String)

    private data class BookRow(val moves: String, val eco: String?, val passage: Passage)

    companion object {
        /** Builds an index straight from the checked-in corpus directory. */
        fun fromCorpus(directory: Path): CorpusBookIndex = CorpusBookIndex(SeedMain.loadCorpus(directory))
    }
}
