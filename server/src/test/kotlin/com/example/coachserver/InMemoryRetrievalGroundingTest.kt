package com.example.coachserver

import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs the production book-first grounding gate everywhere, without Docker or a model. */
// allDistinct/allEqual: Experimental stdlib, test sources only — see CLAUDE.md, "Build quirks".
@OptIn(ExperimentalStdlibApi::class)
class InMemoryRetrievalGroundingTest {

    @Test
    fun `each opening retrieves a passage from its own ECO`() {
        val failures = RetrievalProbes.CASES.mapNotNull { case ->
            val result = repository.retrieve(
                query = "",
                limit = 4,
                movesSan = case.movesSan,
                // null on purpose: this is what the shipping clients send. The server has to
                // identify the opening from the moves alone.
                eco = null,
            )
            val top = result.passages.firstOrNull()
            when {
                result.resolvedEco != case.expectedEco ->
                    "${case.name}: resolved ECO ${result.resolvedEco}, expected ${case.expectedEco}"
                top == null -> "${case.name}: no passages returned"
                !top.title.startsWith(case.expectedEco) ->
                    "${case.name}: top passage '${top.title}' is not in ${case.expectedEco}"
                else -> null
            }
        }

        assertTrue(failures.isEmpty(), "Retrieval returned the wrong opening for:\n${failures.joinToString("\n")}")
    }

    @Test
    fun `the longest matching line wins over its shorter prefix`() {
        val kingsPawn = repository.retrieve("", 4, listOf("e4"), null)
        val sicilian = repository.retrieve("", 4, listOf("e4", "c5"), null)

        assertEquals("B00", kingsPawn.resolvedEco)
        assertEquals("B20", sicilian.resolvedEco)
    }

    @Test
    fun `a line deeper than the book still resolves to the family it belongs to`() {
        val result = repository.retrieve("", 4, listOf("a3", "h6", "a4", "h5"), null)

        assertEquals("A00", result.resolvedEco)
        assertTrue(result.passages.isNotEmpty())
    }

    @Test
    fun `a position with no move history searches its question`() {
        val result = repository.retrieve("development", 4, emptyList(), null)

        assertEquals(null, result.resolvedEco)
        assertTrue(result.passages.isNotEmpty(), "Lexical search must still retrieve passages")
    }

    @Test
    fun `retrieved passages say something beyond restating the ECO code`() {
        val result = repository.retrieve("", 1, listOf("e4", "c5"), null)
        val firstSentence = result.passages.single().text.substringBefore('.')

        assertTrue(
            !firstSentence.contains("is classified as ECO"),
            "Leading sentence is the tautology the composers quote: $firstSentence",
        )
        assertTrue(firstSentence.contains("Sicilian"), "Expected Sicilian content, got: $firstSentence")
    }

    @Test
    fun `every probe returns at most the requested number of passages`() {
        RetrievalProbes.MOVE_PROBES.forEach { moves ->
            (1..4).forEach { limit ->
                val passages = repository.retrieve("", limit, moves, null).passages
                assertTrue(passages.size <= limit, "$moves at limit=$limit returned ${passages.size}")
                assertTrue(
                    passages.allDistinctBy { it.sourceId },
                    "$moves at limit=$limit returned a duplicate passage",
                )
            }
        }
    }

    private companion object {
        val repository = InMemoryPassageRepository(
            SeedMain.loadCorpus(Path.of("corpus")).map { entry ->
                IndexedPassage(
                    passage = entry.passage,
                    eco = entry.eco,
                    moves = entry.moves,
                )
            },
        )
    }
}
