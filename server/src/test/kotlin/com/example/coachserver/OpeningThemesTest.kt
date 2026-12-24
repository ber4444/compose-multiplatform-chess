package com.example.coachserver

import com.example.coachapi.OpeningExplainRequest
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpeningThemesTest {
    @Test
    fun `each theme is read off the moves`() {
        val cases = listOf(
            "a3" to emptyList(),
            "Nf3" to listOf("development"),
            "e4 e5 Ke2" to listOf("castling"),
            "f3 e5 g4 Qh4#" to listOf("castling"),
            "e4 d5" to listOf("tension"),
            // The capture resolves the tension and lands on the center.
            "e4 d5 exd5" to listOf("d5"),
            "e4 d5 e5" to emptyList(),
            // A piece takes the pawn that was in contact.
            "e4 d5 Nc3 a6 Nxd5" to listOf("development"),
            // En passant removes the d5 pawn; the pawn on d6 then touches c7 and e7.
            "e4 a6 e5 d5 exd6" to listOf("tension"),
            "e4 a6 e5 d5 exd6 cxd6" to emptyList(),
        )
        cases.forEach { (moves, terms) -> assertEquals(terms, OpeningThemes.terms(moves.split(' ')), moves) }
    }

    @Test
    fun `an opening's own themes reach their concept notes`() {
        val repository = InMemoryPassageRepository(
            SeedMain.loadCorpus(Path.of("corpus")).map { IndexedPassage(it.passage, it.eco, it.moves) },
        )
        val cases = listOf("Nh3" to "Development", "f3 e5 Kf2" to "King safety", "b4 c5" to "Pawn tension")
        cases.forEach { (line, note) ->
            val moves = line.split(' ')
            val query = OpeningQueryBuilder.build(OpeningExplainRequest(fen = "startpos", movesSan = moves))
            val titles = repository.retrieve(query, 4, moves).passages.map { it.title }
            assertTrue(note in titles, "$line -> $titles")
            assertTrue(titles.first().startsWith("A00"), "The book line still leads: $titles")
        }
    }
}
