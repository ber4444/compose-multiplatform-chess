package com.example.evals

import java.nio.file.Files
import java.time.LocalDate
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuditHarnessTest {

    private val fixture = Path("src/test/resources/device-run-fixture.jsonl")
    private val cases = GoldenCaseLoader.load(Path("golden/candidates.json"))

    private fun candidates(n: Int) = AuditCandidates.Loaded(
        (1..n).map { i ->
            AuditCandidate(
                caseId = "case-$i",
                surface = "move-coach",
                modelText = "model answer $i",
                baselineText = "baseline answer $i",
                baselineName = "DeterministicCoach",
                modelIdentifier = "mlkit-aicore-full",
                context = mapOf("move" to "e4"),
            )
        },
        excluded = 3,
    )

    @Test
    fun `coach pairs keep only rows whose model text the product would have shown`() {
        val rows = DeviceRunLoader.load(fixture)
        // Device verdicts alone: opening-001 was shown, opening-003 was vetoed (so the user saw the
        // baseline on both sides), opening-074 never produced text.
        val byDevice = AuditCandidates.fromCoachRun(rows)
        assertEquals(listOf("opening-001"), byDevice.candidates.map { it.caseId })
        assertEquals(1, byDevice.excluded)
        // Today's validator reverses both verdicts (see DeviceRunScorerTest), and with the golden
        // cases it decides, because it is what a build attached today would show.
        val byToday = AuditCandidates.fromCoachRun(rows, cases)
        assertEquals(listOf("opening-003"), byToday.candidates.map { it.caseId })
        assertEquals(1, byToday.excluded)
        val pair = byToday.candidates.single()
        assertEquals("DeterministicCoach", pair.baselineName)
        assertEquals("hxg3", pair.context["move"])
    }

    @Test
    fun `exports blind pairs without leaking the source into the review sheet`() {
        val pack = AuditHarness.exportBlindAuditPack(candidates(10), sampleSize = 100, seed = 42L, source = "run.jsonl")

        assertEquals(10, pack.reviewEntries.size)
        assertEquals(10, pack.key.eligible)
        assertEquals(3, pack.key.excluded)
        assertEquals("move-coach", pack.key.surface)
        pack.reviewEntries.zip(pack.keyEntries).forEach { (entry, key) ->
            assertEquals(entry.caseId, key.caseId)
            assertEquals("", entry.preferred)
            val modelText = if (key.optionASource == AuditSource.MODEL) entry.optionA else entry.optionB
            assertTrue(modelText.startsWith("model answer"))
        }

        val outDir = Files.createTempDirectory("audit-pack-test")
        try {
            AuditHarness.writeAuditPack(pack, outDir)
            val reviewText = Files.readString(outDir.resolve(AuditHarness.REVIEW_FILE))
            assertFalse("mlkit-aicore-full" in reviewText)
            assertFalse("MODEL" in reviewText)
            assertFalse("BASELINE" in reviewText)
            assertFalse("DeterministicCoach" in reviewText)
            assertTrue("ship bar" in Files.readString(outDir.resolve(AuditHarness.RUBRIC_FILE)))
            assertEquals(pack.reviewEntries, AuditHarness.loadReviewEntries(outDir.resolve(AuditHarness.REVIEW_FILE)))
            assertEquals(pack.key, AuditHarness.loadKey(outDir.resolve(AuditHarness.KEY_FILE)))
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the same seed draws the same sample and sides`() {
        val first = AuditHarness.exportBlindAuditPack(candidates(30), sampleSize = 10, seed = 7L)
        val second = AuditHarness.exportBlindAuditPack(candidates(30), sampleSize = 10, seed = 7L)
        assertEquals(first, second)
        assertEquals(10, first.reviewEntries.size)
    }

    private fun reviewedPack(n: Int, modelWins: Boolean): Pair<List<AuditReviewEntry>, List<AuditKeyEntry>> {
        val pack = AuditHarness.exportBlindAuditPack(candidates(n), sampleSize = n, seed = 7L)
        val reviews = pack.reviewEntries.zip(pack.keyEntries).map { (entry, key) ->
            val modelIsA = key.optionASource == AuditSource.MODEL
            entry.copy(preferred = if (modelIsA == modelWins) "A" else "B")
        }
        return reviews to pack.keyEntries
    }

    @Test
    fun `unblinds preference and hallucination rates against the ship bar`() {
        val (reviews, keys) = reviewedPack(4, modelWins = true)

        val passing = AuditHarness.scoreBlindAudit(reviews, keys, minReviewed = 4)
        assertEquals(4, passing.modelWins)
        assertEquals(0, passing.baselineWins)
        assertEquals(1.0, passing.modelPreferenceOverDecided)
        assertEquals(AuditVerdict.PASS, passing.verdict)

        // Flagging a semantic hallucination on the model fails the bar even when it is preferred.
        val hallucinated = reviews.mapIndexed { idx, entry ->
            if (idx != 0) return@mapIndexed entry
            if (keys[idx].optionASource == AuditSource.MODEL) {
                entry.copy(hallucinationA = true, notes = "invented reason")
            } else {
                entry.copy(hallucinationB = true, notes = "invented reason")
            }
        }
        val failing = AuditHarness.scoreBlindAudit(hallucinated, keys, minReviewed = 4)
        assertEquals(1, failing.modelHallucinations)
        assertEquals(0, failing.baselineHallucinations)
        assertEquals(AuditVerdict.FAIL, failing.verdict)
        assertTrue("FAIL" in failing.render())
        assertTrue("invented reason" in failing.render())

        val (lost, lostKeys) = reviewedPack(4, modelWins = false)
        assertEquals(AuditVerdict.FAIL, AuditHarness.scoreBlindAudit(lost, lostKeys, minReviewed = 4).verdict)
    }

    @Test
    fun `the report and its history record say who reviewed`() {
        val pack = AuditHarness.exportBlindAuditPack(candidates(3), sampleSize = 3, seed = 7L)
        val signed = pack.reviewEntries.mapIndexed { i, entry ->
            // An unreviewed row's signature does not count: it gave no verdict.
            if (i == 2) entry.copy(reviewer = "someone-else") else entry.copy(preferred = "TIE", reviewer = " claude-opus-5-5 ")
        }
        val report = AuditHarness.scoreBlindAudit(signed, pack.keyEntries, minReviewed = 2)
        assertEquals(listOf("claude-opus-5-5"), report.reviewers)
        assertTrue("reviewed by:             claude-opus-5-5" in report.render())
        assertEquals(listOf("claude-opus-5-5"), AuditHarness.historyRecord(report, pack.key).reviewers)

        val unsigned = AuditHarness.scoreBlindAudit(pack.reviewEntries.map { it.copy(preferred = "A") }, pack.keyEntries)
        assertTrue("(unsigned)" in unsigned.render())
    }

    @Test
    fun `fewer reviewed pairs than the audit size is incomplete, never a pass`() {
        val (reviews, keys) = reviewedPack(4, modelWins = true)
        val report = AuditHarness.scoreBlindAudit(reviews, keys)
        assertEquals(AuditVerdict.INCOMPLETE, report.verdict)
        assertFalse(report.passesShipBar)

        val halfDone = reviews.mapIndexed { i, entry -> if (i < 2) entry.copy(preferred = "") else entry }
        val partial = AuditHarness.scoreBlindAudit(halfDone, keys, minReviewed = 4)
        assertEquals(2, partial.unscored)
        assertEquals(AuditVerdict.INCOMPLETE, partial.verdict)
    }

    @Test
    fun `a sheet scored against the wrong key or with a bad verdict is refused`() {
        val (reviews, keys) = reviewedPack(3, modelWins = true)
        val wrongKey = keys.map { it.copy(caseId = "other-${it.caseId}") }
        assertFailsWith<IllegalArgumentException> { AuditHarness.scoreBlindAudit(reviews, wrongKey) }
        assertFailsWith<IllegalStateException> {
            AuditHarness.scoreBlindAudit(listOf(reviews.first().copy(preferred = "maybe")), keys)
        }
        assertFailsWith<IllegalArgumentException> {
            AuditHarness.scoreBlindAudit(listOf(reviews.first(), reviews.first()), keys)
        }
    }

    @Test
    fun `summary and rules qa runs pair only the rows that showed model text`() {
        val summary = Files.createTempFile("summary", ".jsonl")
        val rules = Files.createTempFile("rules", ".jsonl")
        try {
            Files.writeString(summary, """
                {"gameId":"game-001","kind":"Success","modelSummary":"You lost the thread at move 12.","deterministicSummary":"[move-24]: You played Qh5.","playerSide":"WHITE","pgn":"1. e4","modelIdentifier":"mlkit-aicore-full"}
                {"gameId":"game-002","kind":"FellBack","modelSummary":"fallback text","deterministicSummary":"fallback text"}
            """.trimIndent())
            val fromSummary = AuditCandidates.fromSummaryRun(summary)
            assertEquals(listOf("game-001"), fromSummary.candidates.map { it.caseId })
            assertEquals(1, fromSummary.excluded)
            assertEquals("DeterministicGameSummary", fromSummary.candidates.single().baselineName)

            Files.writeString(rules, """
                {"question":"Can a knight jump?","kind":"Model","modelAnswer":"Yes, it may jump. [knight-movement]","groundedAnswer":"A knight moves in an L shape. [knight-movement]"}
                {"question":"Disconnects?","kind":"Grounded","modelAnswer":"Hm","groundedAnswer":"Rule text"}
            """.trimIndent())
            val fromRules = AuditCandidates.fromRulesQaRun(rules)
            assertEquals(1, fromRules.candidates.size)
            assertEquals("Can a knight jump?", fromRules.candidates.single().context["question"])
            assertEquals(1, fromRules.excluded)
        } finally {
            Files.delete(summary)
            Files.delete(rules)
        }
    }

    @Test
    fun `a pairs file round-trips and a scored audit is appended to the history`() {
        val dir = Files.createTempDirectory("audit-history")
        try {
            val pairs = dir.resolve("pairs.jsonl")
            AuditCandidates.writePairsFile(candidates(2).candidates, pairs)
            assertEquals(candidates(2).candidates, AuditCandidates.fromPairsFile(pairs).candidates)

            val pack = AuditHarness.exportBlindAuditPack(candidates(2), seed = 1L, source = "pairs.jsonl")
            val report = AuditHarness.scoreBlindAudit(pack.reviewEntries, pack.keyEntries)
            val record = AuditHarness.historyRecord(report, pack.key, LocalDate.of(2026, 12, 11))
            assertEquals(listOf("mlkit-aicore-full"), record.modelIdentifiers)
            assertEquals(listOf("DeterministicCoach"), record.baselineNames)
            assertEquals(AuditVerdict.INCOMPLETE, record.verdict)

            val history = dir.resolve("history.jsonl")
            AuditHarness.appendHistory(record, history)
            AuditHarness.appendHistory(record, history)
            val lines = Files.readAllLines(history)
            assertEquals(2, lines.size)
            assertTrue(lines.first().contains("\"recordedOn\":\"2026-12-11\""))
            assertTrue(lines.first().contains("\"reviewers\":[]"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
