package com.example.coachserver

import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertTrue

/**
 * Once moves are on the board, every book passage retrieval returns must be a line the game played.
 *
 * Before this was pinned, the ECO-scoped BM25 fill ranked the resolved ECO's other lines by SAN-token
 * overlap. 99 of the 100 golden explainer requests then carried a continuation or an unrelated
 * sibling line, and the composers and the provider prompt read each one as a fact about this game.
 */
class OnBoardRetrievalTest {

    @Test
    fun `book passages returned for a game in progress are lines the game played`() {
        val offBoard = boards.flatMap { moves ->
            val board = MoveSequence.normalizeSan(moves)
            queriesFor(moves).flatMap { query ->
                repository.retrieve(query, LIMIT, moves, null).passages.mapNotNull { passage ->
                    val line = movesById[passage.sourceId] ?: return@mapNotNull null
                    val played = board == line || board.startsWith("$line ")
                    if (played) null else "$moves / '$query' -> ${passage.sourceId} ($line)"
                }
            }
        }

        assertTrue(offBoard.isEmpty(), "Off-board book passages:\n${offBoard.joinToString("\n")}")
    }

    @Test
    fun `the shorter lines a game went through still fill the remaining slots`() {
        // The filter removes siblings rather than emptying the response: the Najdorf has played
        // through several shorter book lines, and those are what the fill should now find.
        val najdorf = listOf("e4", "c5", "Nf3", "d6", "d4", "cxd4", "Nxd4", "Nf6", "Nc3", "a6")
        val result = repository.retrieve(najdorf.joinToString(" "), LIMIT, najdorf, null)
        val bookLines = result.passages.mapNotNull { movesById[it.sourceId] }

        assertTrue(bookLines.size >= 3, "Expected the matched line plus shorter ones, got $bookLines")
    }

    @Test
    fun `a question asked before any move can still retrieve any opening`() {
        val result = repository.retrieve("What is the Sicilian Defence?", LIMIT, emptyList(), null)

        assertTrue(
            result.passages.any { it.title.contains("Sicilian") },
            "No moves means every line is still ahead of the game: ${result.passages.map { it.title }}",
        )
    }

    private fun queriesFor(moves: List<String>): List<String> {
        val opening = moves.take(12).joinToString(" ")
        return listOf(opening) + CHAT_QUESTIONS.map { "$opening $it".trim() }
    }

    private val rows = SeedMain.loadCorpus(Path.of("corpus")).map { IndexedPassage(it.passage, it.eco, it.moves) }
    private val movesById = rows.filter { !it.moves.isNullOrEmpty() }.associate { it.passage.sourceId to it.moves!! }
    private val repository = InMemoryPassageRepository(rows)

    // The probes plus irregular A00 games, the ECO whose many unrelated lines drew most siblings.
    private val boards = RetrievalProbes.MOVE_PROBES.filter(List<String>::isNotEmpty) + listOf(
        listOf("a3"),
        listOf("g4", "d5"),
        listOf("b4", "e5", "Bb2"),
        listOf("Nh3", "d5", "g3"),
    )

    private companion object {
        const val LIMIT = 4
        val CHAT_QUESTIONS = listOf(
            "What is the plan here?",
            "Why develop the knights before the bishops?",
            "What is the French Defence?",
            "Should I castle now?",
        )
    }
}
