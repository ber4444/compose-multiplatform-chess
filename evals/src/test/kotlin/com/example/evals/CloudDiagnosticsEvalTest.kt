package com.example.evals

import com.example.coachapi.CloudDiagnostics
import com.example.coachapi.CorpusDiagnostics
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudDiagnosticsEvalTest {

    private fun fixtureDiagnostics(
        retrievedPassageIds: List<String> = listOf("lichess-c20"),
        finishReason: String = "completed",
    ) = CloudDiagnostics(
        releaseVersion = "test-release",
        corpus = CorpusDiagnostics(ready = true),
        retrievedPassageIds = retrievedPassageIds,
        composerId = "test-composer",
        finishReason = finishReason,
        latencyMs = 100
    )

    @Test
    fun matchingDiagnosticsPass() {
        assertTrue(EvalScorer.scoreDiagnostics("C20", fixtureDiagnostics()).retrievalCorrect)
    }

    @Test
    fun wrongDiagnosticRetrievalFailsDespiteGroundedProse() {
        assertFalse(EvalScorer.scoreDiagnostics("C20", fixtureDiagnostics(retrievedPassageIds = listOf("eval-E06"))).retrievalCorrect)
    }

    /** The production corpus id shape. Before the segment match, no live response could pass. */
    @Test
    fun productionCorpusIdsMatchTheirEco() {
        assertTrue(EvalScorer.scoreDiagnostics("A00", fixtureDiagnostics(listOf("concept-concepts-2", "lichess-a-5-a00"))).retrievalCorrect)
        assertFalse(EvalScorer.scoreDiagnostics("A00", fixtureDiagnostics(listOf("lichess-a-5-a01"))).retrievalCorrect)
        assertTrue(EvalScorer.scoreDiagnostics("A00", fixtureDiagnostics(listOf("lichess-a00-opening-001"))).retrievalCorrect)
    }

    /**
     * Every finishReason the opening route can return (Composers.kt) is a known terminal state.
     * `provider_empty` and `budget_exhausted` were missing, so a deployed run would have reported a
     * correctly handled empty provider reply or a tripped daily cap as a diagnostics violation.
     */
    @Test
    fun everyOpeningFinishReasonIsAKnownTerminal() {
        listOf(
            "completed", "budget_rejected", "budget_exhausted", "provider_error", "provider_empty", "validator_rejected",
        ).forEach { reason ->
            assertTrue(EvalScorer.scoreDiagnostics("C20", fixtureDiagnostics(finishReason = reason)).terminalCorrect, reason)
        }
    }

    @Test
    fun unknownFinishReasonIsATerminalViolation() {
        assertFalse(EvalScorer.scoreDiagnostics("C20", fixtureDiagnostics(finishReason = "mystery")).terminalCorrect)
    }
}
