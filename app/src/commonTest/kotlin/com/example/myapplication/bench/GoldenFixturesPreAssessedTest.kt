package com.example.myapplication.bench

import com.example.ondeviceai.MoveCoachRequest
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GoldenFixturesPreAssessedTest {

    private val assessed = GoldenCaseFixture(
        id = "opening-019",
        tags = listOf("opening", "develops"),
        request = MoveCoachRequest(
            moveUci = "f7f5",
            moveDisplay = "f5",
            deterministicHeadline = "You played f5.",
            deterministicExplanation = "Your pawn on f5 is attacked and nothing defends it.",
            engineDifficultyName = "Hard",
            moveClassName = "MISTAKE",
            motifs = listOf("hangs-piece", "pawn-push"),
            winPercentLost = 17.5,
            betterMoveDisplay = "d5",
        ),
        factsPopulated = true,
    )

    @Test
    fun exportedFactsReplayAsTheSameRequests() = runTest {
        val json = GoldenFixtures.preAssessedJson(listOf(assessed))

        // No engine: a replayed file must not need one.
        val loaded = GoldenFixtures.load(json, engine = null, thinkTimeMs = 1)

        assertFalse(loaded.isFallback)
        assertTrue(loaded.unassessed.isEmpty())
        val replayed = loaded.fixtures.single()
        assertTrue(replayed.factsPopulated)
        assertEquals(assessed.tags, replayed.tags)
        assertEquals(assessed.request, replayed.request)
    }

    @Test
    fun refusesToExportAPlaceholderAsFacts() {
        assertFailsWith<IllegalArgumentException> {
            GoldenFixtures.preAssessedJson(listOf(assessed.copy(factsPopulated = false)))
        }
    }
}
