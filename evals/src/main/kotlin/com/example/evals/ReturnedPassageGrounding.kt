package com.example.evals

import com.example.coachapi.Passage
import com.example.coachserver.MoveSequence

/**
 * One deployed answer, scored against the passages its own response returned.
 * See [EvalScorer.scoreOpeningAgainstReturnedPassages].
 *
 * @property requiredConcepts the case's expected concepts that at least one returned passage
 * supports. Only these are required of the answer.
 * @property unsupportedConcepts the expected concepts no returned passage supports. The answer is
 * not asked to state them: saying them would be inventing them.
 * @property uncoveredConcepts the required concepts the answer failed to discuss.
 * @property anchored whether the answer shares content with at least one returned passage.
 * @property citedBookLines the book lines the answer cites, classified against the board. Reported,
 * never part of [score]; see [BookLineRelation].
 */
data class ReturnedPassageScore(
    val score: OutputScore,
    val requiredConcepts: List<String>,
    val unsupportedConcepts: List<String>,
    val uncoveredConcepts: List<String>,
    val anchored: Boolean,
    val citedBookLines: List<CitedBookLine>,
)

/**
 * How a cited book line's moves relate to the moves on the board.
 *
 * Compared as move order, the way the server's book tier matches a line, not as positions. A line
 * that transposes into the board's position by another move order reads as [DIVERGENT].
 */
enum class BookLineRelation {
    /** The board is in this line: the line is the played moves or a prefix of them. */
    ON_BOARD,

    /** The line extends the played moves. It is where the game could go, not where it is. */
    CONTINUATION,

    /** The line leaves the played moves: some move in it was not played on the board. */
    DIVERGENT,
}

data class CitedBookLine(val sourceId: String, val moves: String, val relation: BookLineRelation)

/**
 * Reads the book line back out of a corpus passage, and the passage ids out of an answer.
 *
 * The response's [Passage] carries no structured move field, only prose. `SeedMain` ends every
 * book passage with "A representative move sequence is <pgn>." and this parses that sentence.
 * The coupling is pinned: `ReturnedPassageGroundingTest` runs every row `SeedMain` builds through
 * [movesOf] and requires the moves the book tier indexes. A change to that sentence fails the test
 * rather than turning every citation into "not a book line".
 */
internal object BookLines {
    private val SEQUENCE = Regex("""A representative move sequence is (.+?)\.\s*$""")
    private val CITATION = Regex("""\[([^\[\]]+)]""")

    /** The passage's normalized book line, or `null` for a passage that is not one (a concept note). */
    fun movesOf(passage: Passage): String? = SEQUENCE.find(passage.text)
        ?.groupValues?.get(1)
        ?.let(MoveSequence::normalizePgn)
        ?.takeIf(String::isNotBlank)

    /** Every bracketed id in [text]; `[a, b]` cites both. */
    fun citedIds(text: String): Set<String> = CITATION.findAll(text)
        .flatMap { it.groupValues[1].split(',', ';') }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toSet()

    fun relation(line: String, board: String): BookLineRelation = when {
        board.isEmpty() -> BookLineRelation.CONTINUATION
        board == line || board.startsWith("$line ") -> BookLineRelation.ON_BOARD
        line.startsWith("$board ") -> BookLineRelation.CONTINUATION
        else -> BookLineRelation.DIVERGENT
    }

    /** The returned book passages [text] cites, each classified against [movesSan]. */
    fun cited(text: String, passages: List<Passage>, movesSan: List<String>): List<CitedBookLine> {
        val ids = citedIds(text)
        val board = MoveSequence.normalizeSan(movesSan)
        return passages.filter { it.sourceId in ids }.mapNotNull { passage ->
            movesOf(passage)?.let { CitedBookLine(passage.sourceId, it, relation(it, board)) }
        }
    }
}

/**
 * Totals for the `deployed-cloud` row's note.
 *
 * The row's grounding column counts answers that failed [EvalScorer.scoreOpeningAgainstReturnedPassages].
 * That number only means something next to how much of the golden set the live corpus could
 * support, so this tally reports that as its own count. Otherwise a golden set the corpus cannot
 * support reads as a clean row.
 */
class ReturnedPassageTally {
    var cases = 0
        private set
    var expectedConcepts = 0
        private set
    var requiredConcepts = 0
        private set
    private val unsupportedByConcept = sortedMapOf<String, Int>()
    var anchoringOnlyCases = 0
        private set
    var uncoveredCases = 0
        private set
    var unanchoredCases = 0
        private set
    var continuationAnswers = 0
        private set
    var divergentAnswers = 0
        private set

    val unsupportedConcepts: Int get() = expectedConcepts - requiredConcepts

    fun record(score: ReturnedPassageScore) {
        cases++
        requiredConcepts += score.requiredConcepts.size
        expectedConcepts += score.requiredConcepts.size + score.unsupportedConcepts.size
        score.unsupportedConcepts.forEach { unsupportedByConcept.merge(it, 1, Int::plus) }
        if (score.requiredConcepts.isEmpty()) anchoringOnlyCases++
        if (score.uncoveredConcepts.isNotEmpty()) uncoveredCases++
        if (!score.anchored) unanchoredCases++
        val relations = score.citedBookLines.map(CitedBookLine::relation).toSet()
        if (BookLineRelation.CONTINUATION in relations) continuationAnswers++
        if (BookLineRelation.DIVERGENT in relations) divergentAnswers++
    }

    fun summary(): String = buildString {
        append("grounded against returned passages: ")
        append("$requiredConcepts of $expectedConcepts expected concepts required, ")
        append("$unsupportedConcepts unsupported by the returned passages")
        if (unsupportedByConcept.isNotEmpty()) {
            append(" (")
            append(unsupportedByConcept.entries.joinToString { (concept, count) -> "$concept $count" })
            append(")")
        }
        append(", $anchoringOnlyCases cases with none supported (anchoring only); ")
        append("violations: $uncoveredCases missed a supported concept, $unanchoredCases unanchored")
        append(" — cited book lines off the board (not scored): ")
        append("$continuationAnswers answers cite a continuation, $divergentAnswers a divergent line")
    }
}
