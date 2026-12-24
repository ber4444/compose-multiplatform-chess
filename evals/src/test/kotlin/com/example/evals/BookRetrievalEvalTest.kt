package com.example.evals

import com.example.coachapi.Passage
import com.example.coachserver.OpeningQueryBuilder
import com.example.coachserver.PassageRetriever
import com.example.coachserver.RetrievalResult
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The `book-retrieval` row is AUTOMATED, which means it can fail the build — so it has to be shown
 * both passing and failing. A criterion never observed failing is untested, and this project has
 * already published one number that could only ever come out clean.
 */
class BookRetrievalEvalTest {

    private fun case(id: String, eco: String, moves: List<String>) = GoldenCase(
        id = id,
        fen = "8/8/8/8/8/8/8/8 w - - 0 1",
        bestMoveUci = "e2e4",
        tags = emptyList(),
        eco = eco,
        movesSan = moves,
    )

    @Test
    fun `correctly labelled openings produce no violation`() {
        val stats = evaluateBookRetrieval(
            listOf(
                case("sicilian", "B20", listOf("e4", "c5")),
                case("french", "C00", listOf("e4", "e6")),
                case("ruy-lopez", "C60", listOf("e4", "e5", "Nf3", "Nc6", "Bb5")),
            ),
            corpusDirectory = CORPUS_DIRECTORY,
        )

        assertEquals(3, stats.cases)
        assertEquals(0, stats.groundingViolations)
    }

    @Test
    fun `an opening resolved to the wrong ECO is a violation`() {
        // The failure this gate is for, staged: retrieval that answers 1.e4 c5 with a Catalan is
        // exactly what shipped, and it was fluent, cited and validator-approved on the way out.
        val stats = evaluateBookRetrieval(
            listOf(case("sicilian-mislabelled", "E06", listOf("e4", "c5"))),
            corpusDirectory = CORPUS_DIRECTORY,
        )

        assertEquals(1, stats.groundingViolations)
        assertTrue(stats.note.contains("resolved B20"), "the note must name what came back: ${stats.note}")
    }

    @Test
    fun `a position with no moves cannot be identified and counts as a violation`() {
        // Not a book miss to shrug at: the opening explainer is only ever invoked on a finished
        // game, so an empty move list means the request lost its history on the way in.
        val stats = evaluateBookRetrieval(
            listOf(case("no-moves", "B20", emptyList())),
            corpusDirectory = CORPUS_DIRECTORY,
        )

        assertEquals(1, stats.groundingViolations)
        assertTrue(stats.note.contains("resolved nothing"), stats.note)
    }

    @Test
    fun `the shipped golden set resolves every case`() {
        // The real gate, run against the real corpus and the real 100 cases — the same call
        // main() makes. If this needs relaxing, the corpus or the normalizer changed.
        val stats = evaluateBookRetrieval(
            GoldenCaseLoader.load(java.nio.file.Path.of("golden/candidates.json")).filter { it.eco != null },
        )

        assertEquals(100, stats.cases)
        assertEquals(0, stats.groundingViolations, stats.note)
    }

    @Test
    fun `the family set covers every ECO volume evenly`() {
        val cases = familyCases()

        assertEquals(mapOf('A' to 20, 'B' to 20, 'C' to 20, 'D' to 20, 'E' to 20), cases.groupingBy { it.eco!!.first() }.eachCount())
        assertEquals(100, cases.map { it.eco }.distinct().size)
    }

    @Test
    fun `the family set resolves every case after it leaves the book`() {
        val stats = evaluateBookRetrieval(familyCases(), route = "book-retrieval-families")

        assertEquals(100, stats.cases)
        assertEquals(0, stats.groundingViolations, stats.note)
    }

    @Test
    fun `a retriever that always answers A00 passes the candidates but fails the family set`() {
        // Why the family set exists. All 100 candidates are A00, so this broken retriever scores
        // 100% on them.
        val alwaysA00 = object : PassageRetriever {
            override fun retrieve(query: String, limit: Int, movesSan: List<String>, eco: String?) =
                RetrievalResult(listOf(Passage("stuck", "A00 — Amar Opening", "Always the same.")), "A00")
        }
        val candidates = GoldenCaseLoader.load(Path.of("golden/candidates.json"))

        assertEquals(0, evaluateBookRetrieval(candidates, retriever = alwaysA00).groundingViolations)
        assertTrue(evaluateBookRetrieval(familyCases(), retriever = alwaysA00).groundingViolations >= 99)
    }

    /** Pins the counts in `golden/label-review-2026-12.md`. The labels come from the board, so these can fall short. */
    @Test
    fun `the label review's concept counts match the live corpus`() {
        val candidates = conceptSupport(GoldenCaseLoader.load(Path.of("golden/candidates.json")))
        assertEquals(155, candidates.expectedConcepts)
        assertEquals(154, candidates.requiredConcepts, candidates.summary())

        val families = conceptSupport(familyCases())
        assertEquals(299, families.expectedConcepts)
        assertEquals(246, families.requiredConcepts, families.summary())
    }

    private fun conceptSupport(cases: List<GoldenCase>): ReturnedPassageTally {
        val retriever = corpusRetriever()
        return ReturnedPassageTally().apply {
            cases.forEach { case ->
                val passages = retriever.retrieve(OpeningQueryBuilder.build(case.toOpeningRequest()), 4, case.movesSan, null).passages
                record(EvalScorer.scoreOpeningAgainstReturnedPassages(case, "", passages))
            }
        }
    }

    private fun familyCases() = GoldenCaseLoader.load(Path.of(OPENINGS_BY_FAMILY))
}
