package com.example.coachserver

import com.example.coachapi.Passage
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LexicalRetrievalTest {
    @Test
    fun `concept questions retrieve their reference with and without opening history`() {
        val cases = listOf(
            "Why should I develop knights and bishops early?" to "Development",
            "How does castling protect my king?" to "King safety",
            "Should I capture or maintain pawn tension?" to "Pawn tension",
            "Why control central squares?" to "Central control",
        )
        for ((query, title) in cases) {
            for (moves in listOf(emptyList(), listOf("e4", "c5"))) {
                val result = repository.retrieve(query, 4, moves, null)
                assertTrue(result.passages.any { it.title.removePrefix("# ") == title }, "$query after $moves: ${result.passages.map { it.title }}")
                if (moves.isNotEmpty()) {
                    assertEquals("B20", result.resolvedEco)
                    assertTrue(result.passages.first().title.startsWith("B20"))
                }
            }
        }
    }

    @Test
    fun `an incorrect ECO hint cannot override an exact move match`() {
        val result = repository.retrieve("French defence", 4, listOf("e4", "c5"), "C00")
        assertEquals("B20", result.resolvedEco)
        assertTrue(result.passages.first().title.startsWith("B20"))
    }

    @Test
    fun `unknown and blank questions do not manufacture unrelated references`() {
        for (query in listOf("", "the and why", "xyzzyplugh")) {
            assertTrue(repository.retrieve(query, 4, emptyList(), null).passages.isEmpty())
            val book = repository.retrieve(query, 4, listOf("e4", "c5"), null)
            assertTrue(book.passages.isNotEmpty())
            assertTrue(book.passages.all { it.title.startsWith("B20") })
        }
    }

    @Test
    fun `ranking breaks ties by source id and handles zero limits`() {
        val repo = InMemoryPassageRepository(listOf(
            IndexedPassage(Passage("z", "Development", "Develop knights early"), null, null),
            IndexedPassage(Passage("a", "Development", "Develop knights early"), null, null),
        ))
        assertEquals(listOf("a", "z"), repo.retrieve("development", 4).passages.map { it.sourceId })
        assertTrue(repo.retrieve("development", 0).passages.isEmpty())
    }

    private val repository = InMemoryPassageRepository(SeedMain.loadCorpus(Path.of("corpus")).map {
        IndexedPassage(it.passage, it.eco, it.moves)
    })
}
