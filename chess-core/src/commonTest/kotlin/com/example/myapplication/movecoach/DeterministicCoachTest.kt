package com.example.myapplication.movecoach

import com.example.myapplication.FenConverter
import com.example.myapplication.MotifDetector
import com.example.myapplication.MoveAssessment
import com.example.myapplication.MoveClass
import com.example.myapplication.MoveRecord
import com.example.myapplication.Set
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replaces the deleted `MoveCoachFallbackTest`, which drove headlines off `deterministicTags`
 * (`TAG_CHECKMATE`, `TAG_CHECK`, …). That input model is gone: headlines now come from
 * [MoveAssessment]'s `moveClass` + motifs, so the old cases could not be ported mechanically.
 *
 * This matters more than it used to, not less. Per the RAG-3 kill criterion the deterministic text
 * is the *shipped* per-move line whenever the model loses on the scorecard — so these two functions
 * are the product, not a degraded mode.
 */
// allDistinct/allEqual: Experimental stdlib, test sources only — see CLAUDE.md, "Build quirks".
@OptIn(ExperimentalStdlibApi::class)
class DeterministicCoachTest {

    private fun record(
        san: String = "Nf3",
        uci: String = "g1f3",
        assessment: MoveAssessment? = null,
    ) = MoveRecord(uci = uci, san = san, fenAfter = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR b KQkq - 0 1", assessment = assessment)

    private fun assessment(
        moveClass: MoveClass = MoveClass.GOOD,
        motifs: List<String> = emptyList(),
        cpPlayed: Int = 0,
    ) = MoveAssessment(
        cpBefore = 0,
        cpPlayed = cpPlayed,
        cpBest = 0,
        cpLoss = 0,
        moveClass = moveClass,
        motifs = motifs,
    )

    // --- headline ---------------------------------------------------------------------------

    @Test
    fun `headline degrades to the move when there is no assessment`() {
        // Backfill hasn't run, or the engine was unavailable — must still say something true.
        // Just the move: with no assessment there is no verdict to name, and "You played Nf3" only
        // restated an action the user had taken two seconds earlier.
        assertEquals("Nf3", DeterministicCoach.buildHeadline(record()))
    }

    @Test
    fun `headline pairs the class with the top motif`() {
        val headline = DeterministicCoach.buildHeadline(
            record(assessment = assessment(MoveClass.BLUNDER, listOf("hangs-piece"))),
        )
        assertEquals("Blunder — hangs a piece", headline)
    }

    @Test
    fun `headline finds a recognized motif behind an unmapped one`() {
        // Order-independence. buildHeadline used to take motifs.first() blindly, so a leading
        // unmapped entry suppressed the real tactic: every case in the eval golden set is tagged
        // "opening" first, and every headline came out as the bare move. buildExplanation used
        // contains() and was never order-dependent, so the two halves disagreed.
        val headline = DeterministicCoach.buildHeadline(
            record(assessment = assessment(MoveClass.BLUNDER, listOf("opening", "hangs-piece"))),
        )
        assertEquals("Blunder — hangs a piece", headline)
    }

    @Test
    fun `headline falls back to the move when every motif is unmapped`() {
        val headline = DeterministicCoach.buildHeadline(
            record(assessment = assessment(MoveClass.MISTAKE, listOf("opening", "some-future-motif"))),
        )
        assertEquals("Mistake — Nf3", headline)
    }

    @Test
    fun `headline uses uci when san is blank`() {
        val headline = DeterministicCoach.buildHeadline(
            record(san = "", assessment = assessment(MoveClass.BEST)),
        )
        assertEquals("Best move — g1f3", headline)
    }

    @Test
    fun `every move class renders a distinct label`() {
        // Guards the `when` in buildHeadline: a new MoveClass must be given a label, not fall
        // through to something generic.
        val labels = MoveClass.entries.map {
            DeterministicCoach.buildHeadline(record(assessment = assessment(it)))
        }
        assertTrue(labels.allDistinct(), "two MoveClass values render identically: $labels")
    }

    // --- explanation ------------------------------------------------------------------------

    @Test
    fun `explanation degrades without an assessment`() {
        assertEquals(
            "It is a standard choice for this position.",
            DeterministicCoach.buildExplanation(record()),
        )
    }

    @Test
    fun `motif priority puts hangs-piece ahead of positional motifs`() {
        // The `when` is first-match-wins and ordered by severity: a hung piece is the thing to say,
        // even if the move also develops.
        val explanation = DeterministicCoach.buildExplanation(
            record(assessment = assessment(motifs = listOf("develops", "hangs-piece"))),
        )
        assertTrue("undefended" in explanation, explanation)
    }

    @Test
    fun `the win-probability fallback rounds the loss`() {
        // 0 to -200 cp loses 17.62 points of win probability; toInt() said 17% (#224). The prompt
        // builder in :onDeviceAi rounds the same way, so both quote the same number.
        val explanation = DeterministicCoach.buildExplanation(
            record(assessment = MoveAssessment(
                cpBefore = 0, cpPlayed = -200, cpBest = 0, cpLoss = 200,
                moveClass = MoveClass.MISTAKE, motifs = emptyList()
            )),
            playerSide = Set.WHITE,
        )
        assertTrue("by 18%" in explanation, explanation)
    }

    @Test
    fun `explanation falls back to win probability or positional claim when no motif matches`() {
        val blunder = DeterministicCoach.buildExplanation(
            record(assessment = MoveAssessment(
                cpBefore = 300, cpPlayed = 0, cpBest = 300, cpLoss = 300,
                moveClass = MoveClass.BLUNDER, motifs = emptyList()
            )),
        )
        assertTrue("drops your winning chances by" in blunder, blunder)

        val solid = DeterministicCoach.buildExplanation(
            record(assessment = MoveAssessment(
                cpBefore = 0, cpPlayed = 0, cpBest = 0, cpLoss = 0,
                moveClass = MoveClass.GOOD, motifs = emptyList()
            )),
        )
        assertTrue("solid, positional move" in solid, solid)
    }

    @Test
    fun `no explanation template exceeds the 300-char panel cap`() {
        // The cap is a layout constraint — the panel sits under a board on a phone. A Nano run was
        // rejected at 314 chars for repeating itself; the deterministic path must not do the same.
        //
        // This used to force truncation by handing in a 400-character SAN, which worked only while
        // the explanation opened with "You played <move>." Dropping that prefix left the move out of
        // the body entirely, so no input can inflate it any more and the truncation branch in
        // buildExplanation is now purely defensive. What is still worth pinning is the real claim:
        // every template, plus the no-assessment and evaluation fallbacks, fits.
        val motifs = listOf(
            "hangs-piece", "defends", "material-swing", "recapture", "threatens", "fork", "pin",
            "skewer", "discovered-attack", "center-control", "develops", "king-safety",
            "castle-kingside", "castle-queenside", "pawn-push",
        )
        val explanations = motifs.map { motif ->
            DeterministicCoach.buildExplanation(record(assessment = assessment(motifs = listOf(motif))))
        } + listOf(
            DeterministicCoach.buildExplanation(record()),
            DeterministicCoach.buildExplanation(record(assessment = assessment(cpPlayed = 900))),
            DeterministicCoach.buildExplanation(record(assessment = assessment(cpPlayed = 0))),
        )
        for (explanation in explanations) {
            assertTrue(explanation.isNotBlank(), "blank explanation")
            assertTrue(explanation.length <= 300, "was ${explanation.length}: $explanation")
        }
    }

    @Test
    fun `explanation does not restate the move`() {
        val explanation = DeterministicCoach.buildExplanation(
            record(assessment = assessment(motifs = listOf("develops"))),
        )
        assertTrue("Nf3" !in explanation, explanation)
        assertTrue("You played" !in explanation, explanation)
    }

    @Test
    fun `a pawn move is not explained by a pin it did not make`() {
        // Golden case opening-086, end to end through the detector (#222). a2-a4 was explained as
        // "Your bishop on b2 pins the pawn on g7 against the rook on h8." The bishop had pinned g7
        // since move 2. Every player without an on-device model saw that sentence as the reason for
        // a4, and a model handed it said a4 created the pin.
        val fenBefore = "rnbqkbnr/pp2pppp/2p5/3p4/1P6/8/PBPPPPPP/RN1QKBNR w KQkq - 0 3"
        val fenAfter = "rnbqkbnr/pp2pppp/2p5/3p4/PP6/8/1BPPPPPP/RN1QKBNR b KQkq - 0 3"
        val detected = MotifDetector.detectDetailed(
            FenConverter.fenToGameState(fenBefore),
            FenConverter.fenToGameState(fenAfter),
            Set.WHITE,
            toSquare = Pair(4, 0),
            fromSquare = Pair(6, 0),
        )
        val explanation = DeterministicCoach.buildExplanation(
            MoveRecord(
                uci = "a2a4",
                san = "a4",
                fenAfter = fenAfter,
                assessment = MoveAssessment(
                    cpBefore = 0, cpPlayed = 0, cpBest = 0, cpLoss = 0,
                    moveClass = MoveClass.EXCELLENT,
                    motifs = detected.motifs,
                    motifDetails = detected.details,
                ),
            ),
            Set.WHITE,
        )
        assertTrue("pin" !in explanation, explanation)
        assertEquals("It gains space and opens lines.", explanation)
    }
}
