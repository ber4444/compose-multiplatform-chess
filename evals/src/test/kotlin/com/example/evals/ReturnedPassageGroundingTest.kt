package com.example.evals

import com.example.coachapi.Passage
import com.example.coachserver.SeedMain
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The `deployed-cloud` row's grounding rule, shown passing and failing on the passages the live
 * corpus actually produces. They are built here by the same `SeedMain` the server image uses, so a
 * change to how passages are written reaches these tests.
 */
class ReturnedPassageGroundingTest {

    private val corpus = SeedMain.loadCorpus(Path.of(CORPUS_DIRECTORY))

    private fun passage(sourceId: String): Passage =
        corpus.first { it.passage.sourceId == sourceId }.passage

    /** `1. Nh3`, `1. Nh3 d5 2. g3 e5 3. f4` (Paris Gambit), and the "Central control" concept note. */
    private val amar = passage("lichess-a-1-a00")
    private val parisGambit = passage("lichess-a-2-a00")
    private val centralControl = passage("concept-concepts-1")
    private val developmentNote = passage("concept-concepts-2")

    /** Golden case `opening-001`, verbatim. */
    private val nh3 = GoldenCase(
        id = "opening-001",
        fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
        bestMoveUci = "g1h3",
        tags = listOf("opening", "develops"),
        eco = "A00",
        movesSan = listOf("Nh3"),
        expectedConcepts = listOf("development", "center"),
    )

    /** What the v42 deployment answered for `opening-001` on 2026-11-28. */
    private val liveNh3Answer = "The Amar Opening begins with 1. Nh3 and delays the central clash to steer " +
        "play away from mainstream theory [lichess-a-1-a00]. The Paris Gambit variation is defined by f4 " +
        "at move 3 [lichess-a-2-a00]."

    @Test
    fun `the A00 passages the corpus builds never support development`() {
        // The premise of the whole rule. If the corpus starts saying "develop" for A00, the old
        // coverage-only score becomes meaningful again and this row's note should show it.
        val a00 = corpus.filter { it.eco == "A00" }.map { it.passage }

        assertEquals(144, a00.size)
        assertTrue(a00.none { ConceptVocabulary.isCovered("development", it.text) })
        assertTrue(a00.all { ConceptVocabulary.isCovered("center", it.text) })
    }

    @Test
    fun `a live answer that names its opening and cites it passes`() {
        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, liveNh3Answer, listOf(amar, parisGambit))

        assertTrue(scored.score.grounded)
        assertEquals(listOf("center"), scored.requiredConcepts)
        assertEquals(listOf("development"), scored.unsupportedConcepts)
        assertTrue(scored.anchored)
    }

    @Test
    fun `the local rows still require every expected concept`() {
        // Not loosened: the same answer fails the fixture-passage rule, because that passage states
        // development and the answer does not.
        val fixture = "Both sides fight for central squares with their pawns and develop their minor pieces."

        assertFalse(EvalScorer.scoreOpening(nh3, liveNh3Answer, fixture).grounded)
    }

    @Test
    fun `a concept the returned passages support is still required`() {
        // Same passages, same opening, but the answer drops the centre that every A00 passage
        // states ("delay the central clash").
        val noCenter = "The Amar Opening begins with 1. Nh3 and steers play away from mainstream theory " +
            "[lichess-a-1-a00]."

        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, noCenter, listOf(amar))

        assertFalse(scored.score.grounded)
        assertEquals(listOf("center"), scored.uncoveredConcepts)
        assertTrue(scored.anchored)
    }

    @Test
    fun `development is required once a returned passage supports it`() {
        val passages = listOf(amar, developmentNote)
        val silent = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, liveNh3Answer, passages)
        val says = EvalScorer.scoreOpeningAgainstReturnedPassages(
            nh3,
            "$liveNh3Answer The knight develops toward an active square [concept-concepts-2].",
            passages,
        )

        assertEquals(listOf("development", "center"), silent.requiredConcepts)
        assertFalse(silent.score.grounded)
        assertEquals(listOf("development"), silent.uncoveredConcepts)
        assertTrue(says.score.grounded)
    }

    @Test
    fun `a fluent answer about a different opening fails against the returned passages`() {
        // Covers "center", cites a returned id, and is about the Sicilian. Coverage alone would pass
        // it; it shares nothing with the passages it cites.
        val sicilian = "The Sicilian Defence answers e4 with c5, fighting for the center and aiming for " +
            "queenside counterplay [lichess-a-1-a00]."

        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, sicilian, listOf(amar, parisGambit))

        assertTrue(scored.uncoveredConcepts.isEmpty())
        assertFalse(scored.anchored)
        assertFalse(scored.score.grounded)
    }

    @Test
    fun `a response with no passages has nothing to be grounded in`() {
        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, liveNh3Answer, emptyList())

        assertFalse(scored.score.grounded)
        assertEquals(listOf("development", "center"), scored.unsupportedConcepts)
    }

    @Test
    fun `a case with no supported concept is scored on anchoring alone`() {
        val tension = nh3.copy(id = "tension", expectedConcepts = listOf("pawn tension", "counterplay"))

        val anchored = EvalScorer.scoreOpeningAgainstReturnedPassages(tension, liveNh3Answer, listOf(amar))
        val unanchored = EvalScorer.scoreOpeningAgainstReturnedPassages(
            tension,
            "Queenside counterplay follows from the pawn tension.",
            listOf(amar),
        )

        assertTrue(anchored.requiredConcepts.isEmpty())
        assertTrue(anchored.score.grounded)
        assertFalse(unanchored.score.grounded)
    }

    @Test
    fun `citing the Paris Gambit for 1 Nh3 is a continuation, citing the board's own line is not`() {
        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, liveNh3Answer, listOf(amar, parisGambit))

        assertEquals(
            listOf(
                CitedBookLine("lichess-a-1-a00", "Nh3", BookLineRelation.ON_BOARD),
                CitedBookLine("lichess-a-2-a00", "Nh3 d5 g3 e5 f4", BookLineRelation.CONTINUATION),
            ),
            scored.citedBookLines,
        )
        // Reported, not scored: the claim is true of its source.
        assertTrue(scored.score.grounded)
    }

    @Test
    fun `a sibling line that leaves the board is divergent`() {
        // Fool's Mate on the board, the Hammerschlag (1. f3 e5 2. Kf2) cited: both A00, both
        // reachable by the ECO-scoped fill, and 2. Kf2 was not played.
        val foolsMate = listOf("f3", "e5", "g4", "Qh4#")
        val case = nh3.copy(id = "fools-mate", movesSan = foolsMate)
        val answer = "In the Hammerschlag, White plays Kf2 on move 2, moving the king to f2 [lichess-a-11-a00]."

        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(
            case,
            answer,
            listOf(passage("lichess-a-8-a00"), passage("lichess-a-11-a00")),
        )

        assertEquals(listOf(BookLineRelation.DIVERGENT), scored.citedBookLines.map { it.relation })
    }

    @Test
    fun `returned lines the answer does not cite are not counted`() {
        val citesOnlyItsOwn = "The Amar Opening begins with 1. Nh3 and delays the central clash [lichess-a-1-a00]."

        val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, citesOnlyItsOwn, listOf(amar, parisGambit))

        assertEquals(listOf(BookLineRelation.ON_BOARD), scored.citedBookLines.map { it.relation })
    }

    @Test
    fun `board relation compares move order`() {
        assertEquals(BookLineRelation.ON_BOARD, BookLines.relation("e4 c5", "e4 c5"))
        assertEquals(BookLineRelation.ON_BOARD, BookLines.relation("e4", "e4 c5 Nf3"))
        assertEquals(BookLineRelation.CONTINUATION, BookLines.relation("e4 c5 Nf3", "e4 c5"))
        assertEquals(BookLineRelation.DIVERGENT, BookLines.relation("e4 e5", "e4 c5"))
        // A prefix of a move's text is not a prefix of the line: "e4 c" must not match "e4 c5".
        assertEquals(BookLineRelation.DIVERGENT, BookLines.relation("e4 c5", "e4 c"))
    }

    @Test
    fun `every book passage SeedMain writes parses back to the moves the book tier indexes`() {
        // The parser reads prose, so this is the pin on SeedMain's sentence: change it, and this
        // fails before every citation silently becomes "not a book line".
        val book = corpus.filter { it.moves != null }
        val concepts = corpus.filter { it.moves == null }

        assertTrue(book.size > 3_000)
        book.forEach { assertEquals(it.moves, BookLines.movesOf(it.passage), it.passage.sourceId) }
        concepts.forEach { assertNull(BookLines.movesOf(it.passage), it.passage.sourceId) }
    }

    @Test
    fun `citations are read from brackets, including several in one`() {
        assertEquals(
            setOf("lichess-a-1-a00", "concept-concepts-1", "lichess-a-2-a00"),
            BookLines.citedIds("One [lichess-a-1-a00]. Two [concept-concepts-1, lichess-a-2-a00]."),
        )
    }

    @Test
    fun `the tally reports unsupported concepts as their own count`() {
        val tally = ReturnedPassageTally()
        tally.record(EvalScorer.scoreOpeningAgainstReturnedPassages(nh3, liveNh3Answer, listOf(amar, parisGambit)))
        tally.record(
            EvalScorer.scoreOpeningAgainstReturnedPassages(
                nh3.copy(expectedConcepts = listOf("pawn tension", "counterplay")),
                "The Amar Opening begins with 1. Nh3 [lichess-a-1-a00].",
                listOf(amar, centralControl),
            ),
        )

        assertEquals(2, tally.cases)
        assertEquals(4, tally.expectedConcepts)
        assertEquals(1, tally.requiredConcepts)
        assertEquals(3, tally.unsupportedConcepts)
        assertEquals(1, tally.anchoringOnlyCases)
        assertEquals(1, tally.continuationAnswers)
        assertEquals(0, tally.divergentAnswers)
        val summary = tally.summary()
        assertTrue("1 of 4 expected concepts required, 3 unsupported" in summary, summary)
        assertTrue("(counterplay 1, development 1, pawn tension 1)" in summary, summary)
        assertTrue("1 answers cite a continuation, 0 a divergent line" in summary, summary)
    }
}
