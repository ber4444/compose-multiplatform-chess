package com.example.evals

import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuditHarnessTest {

    private val fixture = Path("src/test/resources/device-run-fixture.jsonl")

    @Test
    fun `exports blind pairs without leaking model source into review entries`() {
        val rows = DeviceRunLoader.load(fixture)
        val pack = AuditHarness.exportBlindAuditPack(rows, sampleSize = 100, seed = 42L)

        // Only 2 of the 3 fixture rows have non-blank rawOutput + deterministicExplanation
        assertEquals(2, pack.reviewEntries.size)
        assertEquals(2, pack.keyEntries.size)
        pack.reviewEntries.forEach { entry ->
            assertTrue(entry.optionA.isNotBlank() && entry.optionB.isNotBlank())
            assertEquals("", entry.preferred)
            assertFalse(entry.hallucinationA)
            assertFalse(entry.hallucinationB)
        }

        val outDir = Files.createTempDirectory("audit-pack-test")
        try {
            AuditHarness.writeAuditPack(pack, outDir)
            val reviewText = Files.readString(outDir.resolve("audit-review.jsonl"))
            assertFalse("mlkit-aicore-full" in reviewText)
            assertFalse("MODEL" in reviewText)
            assertFalse("DETERMINISTIC" in reviewText)
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `unblinds pairwise preference and semantic hallucination rates against ship bar`() {
        val rows = DeviceRunLoader.load(fixture)
        val pack = AuditHarness.exportBlindAuditPack(rows, sampleSize = 100, seed = 7L)

        val winningReviews = pack.reviewEntries.zip(pack.keyEntries).map { (entry, key) ->
            val modelChoice = if (key.optionASource == AuditSource.MODEL) "A" else "B"
            entry.copy(preferred = modelChoice)
        }
        val passing = AuditHarness.scoreBlindAudit(winningReviews, pack.keyEntries)
        assertEquals(2, passing.modelWins)
        assertEquals(0, passing.baselineWins)
        assertEquals(1.0, passing.modelPreferenceOverDecided)
        assertTrue(passing.passesShipBar)

        // Flagging a semantic hallucination on the model fails the ship bar even when preferred.
        val hallucinatedReviews = winningReviews.mapIndexed { idx, entry ->
            if (idx == 0) {
                val key = pack.keyEntries[idx]
                if (key.optionASource == AuditSource.MODEL) {
                    entry.copy(hallucinationA = true, notes = "invented reason")
                } else {
                    entry.copy(hallucinationB = true, notes = "invented reason")
                }
            } else {
                entry
            }
        }
        val failing = AuditHarness.scoreBlindAudit(hallucinatedReviews, pack.keyEntries)
        assertEquals(1, failing.modelHallucinations)
        assertEquals(0, failing.baselineHallucinations)
        assertFalse(failing.passesShipBar)
        assertTrue("FAIL" in failing.render())
    }
}
