package com.example.evals

import kotlin.io.path.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Pins the device-JSONL ingest, which nothing else can: the producer is `AndroidBenchRunner` on a
 * phone, so a schema change there is invisible to CI until someone spends 13 minutes re-running a
 * benchmark.
 *
 * The fixture rows are **verbatim** from the 2026-08-15 Pixel 10 Pro XL run — one validator-accepted,
 * one vetoed, one that never produced text because AICore refuses to generate in the background.
 * Hand-written rows were tried first and were worse than useless: they asserted agreement between
 * this scorer and a device verdict that had been made up to match, which is the one thing this test
 * exists to check.
 */
class DeviceRunScorerTest {

    private val cases = GoldenCaseLoader.load(Path("golden/candidates.json"))
    private val fixture = Path("src/test/resources/device-run-fixture.jsonl")

    private fun report(lines: List<String> = fixture.readLines()): DeviceRunReport {
        val file = createTempFile(suffix = ".jsonl")
        file.writeText(lines.joinToString("\n"))
        return scoreDeviceRun(DeviceRunLoader.load(file), cases)
    }

    /**
     * The load-bearing one, and it has exactly two ways to fail. A disagreement means either the
     * row's recorded facts no longer rebuild the request the device validated against — drift, and
     * every quality number is then scored against a different prompt than the one that shipped — or
     * a validator rule has been added since the run, in which case the disagreement *is* the
     * measurement of that rule against real recorded output.
     *
     * Both fixture rows disagree, in opposite directions, and each names a change since the run:
     *
     * - `opening-001` — newly **rejected** by `validateBetterMoveAttribution`. The device accepted
     *   *"the engine thought e4 would have been a better choice … because it develops a piece"*
     *   because no rule then covered attribution.
     * - `opening-003` — newly **accepted**. The device vetoed it on the text that survived
     *   `stripConversationalFiller`, which then ran the preamble to the first period and deleted
     *   the sentence carrying the move and its reason. With the preamble bounded, the whole answer
     *   is scored and it passes.
     */
    @Test
    fun `agrees with the device except where a rule was added since the run`() {
        val report = report()
        assertEquals(listOf("opening-001", "opening-003"), report.disagreements)
        assertEquals(2, report.scored)
        assertEquals(1, report.modelGrounded)
    }

    /**
     * Both rows that carry text carry a baseline, scored as their own column.
     *
     * On a current run one of these would be rejected by a rule that cannot mean here what it says:
     * `DeterministicCoach`'s win-probability line is the same sentence as the prompt's
     * `It drops your winning chances by N%` fact, so it echoes the prompt by construction. On the
     * full 100-case run that rule accounted for 17 of the 28 baseline rejections, and reading
     * `72/100` as a verdict on `DeterministicCoach` is the mistake this breakdown exists to prevent.
     *
     * This fixture predates #224. Its `opening-001` baseline was written when both sides truncated
     * the 7.53-point loss to "7%"; the rebuilt prompt now rounds it to "8%", so the recorded line no
     * longer matches the prompt line and both baselines pass. That is drift in an old recording, not
     * a change in what the rule measures, and the next test pins the rule itself.
     */
    @Test
    fun `scores the deterministic baseline as its own column`() {
        val report = report()
        assertEquals(2, report.baselineScored)
        assertEquals(2, report.baselineGrounded)
        assertEquals(emptyMap(), report.baselineRejections)
    }

    /** The `opening-001` row as a run recorded after #224 would carry it: both sides say 8%. */
    @Test
    fun `echoes the prompt when the baseline and the prompt quote the same loss`() {
        val rounded = fixture.readLines().map { line ->
            line.replace(
                "It drops your winning chances by 7%. e4 was stronger.",
                "It drops your winning chances by 8%. e4 was stronger.",
            )
        }
        val report = report(rounded)
        assertEquals(1, report.baselineGrounded)
        assertEquals(mapOf("echoed the prompt instead of answering it" to 1), report.baselineRejections)
    }

    @Test
    fun `a row that never produced text is not counted as ungrounded`() {
        val report = report()
        assertEquals(1, report.unusable.values.sum())
        assertTrue(
            report.unusable.keys.single().contains("Background usage is blocked"),
            "expected the AICore foreground error, got ${report.unusable.keys}",
        )
    }

    /** A placeholder run must never reach a quality column, however plausible its text reads. */
    @Test
    fun `placeholder rows are excluded from scoring entirely`() {
        val degraded = fixture.readLines().map {
            it.replace("\"factsPopulated\":true", "\"factsPopulated\":false")
        }
        val report = report(degraded)
        assertEquals(0, report.scored)
        assertEquals(0, report.baselineScored)
        assertEquals(3, report.placeholderRows)
    }

    @Test
    fun `unknown columns from a newer device build do not fail the load`() {
        val extended = fixture.readLines().map { it.dropLast(1) + ""","addedByALaterBuild":42}""" }
        assertEquals(2, report(extended).scored)
    }

    /**
     * A summary run must be refused by name, not by `MissingFieldException`.
     *
     * `AndroidSummaryBench` writes to the same directory with a similar filename, so this is the
     * mistake a human actually makes. The old failure — a stack trace ending in the deserializer —
     * reads like a broken scorer and sends you to debug the wrong file.
     */
    @Test
    fun `a game summary run is refused with a message that names the reason`() {
        val summaryRow = """
            {"gameId":"game-001","plies":42,"playerBlunders":1,"result":"0-1",
            "modelIdentifier":"mlkit-aicore-full","deviceModel":"Pixel 10 Pro XL","osVersion":"17",
            "kind":"Success","elapsedMs":10694,"fallbackReason":"None",
            "deterministicSummary":"Three moments decided this game. [move-3]: You played c3.",
            "pgn":"1. e4 e5 2. c3 d5","modelSummary":"Okay, let's take a look at the game."}
        """.trimIndent().replace("\n", "")
        val file = createTempFile(suffix = ".jsonl").also { it.writeText(summaryRow) }

        val failure = assertFailsWith<IllegalStateException> { DeviceRunLoader.load(file) }
        val message = failure.message.orEmpty()
        assertTrue("Game Summary" in message, "should name the run kind, got: $message")
        assertTrue(
            "assessments" in message,
            "should say *why* it cannot be scored, not just that it cannot: $message",
        )
    }

    /** The guard keys off the row shape, so a coach run must survive it untouched. */
    @Test
    fun `a coach run is not mistaken for a summary run`() {
        assertEquals(2, report(fixture.readLines()).scored)
    }

    @Test
    fun `extracts layer 3 latency memory and thermal telemetry ignoring zeroed failed rows`() {
        val report = report()
        assertEquals(985L, report.initP50Ms)
        assertEquals(550L, report.ttftP50Ms)
        assertEquals(587L, report.ttftP95Ms)
        assertEquals(4385L, report.completeP50Ms)
        assertEquals(5229L, report.completeP95Ms)
        assertEquals(0, report.thermalEscalations)
        assertTrue((report.peakMemoryMb ?: 0.0) > 130.0)
        // One validator veto and one ErrorCode 30 background block: both silent in the app.
        assertEquals(mapOf(FallbackUiState.SILENT to 2), report.fallbackUiStates)
        val rendered = report.render()
        assertTrue("[L2 Grounding & Validator Parity]" in rendered)
        assertTrue("[L3 Inference & Device Resources]" in rendered)
        assertTrue("[L4 Product Quality & Baseline Comparison]" in rendered)
    }

    /** Runs recorded before the end-to-end columns existed must still score, with those lines n/a. */
    @Test
    fun `a run without end-to-end columns reports them as n-a`() {
        val report = report()
        assertEquals(null, report.routingP50Ms)
        assertEquals(null, report.assessmentP50Ms)
        assertEquals(null, report.e2eFirstTextP50Ms)
        assertEquals(0, report.e2eSamples)
        assertTrue("e2e first text p50/p95: n/a" in report.render())
    }

    @Test
    fun `end-to-end latency adds assessment and routing to generation`() {
        // Per case: assessment ms, route start and route decided as offsets before generateStartMs.
        val legs = mapOf(
            "opening-001" to Triple(1000L, 20L, 10L),
            "opening-003" to Triple(2000L, 40L, 35L),
            "opening-074" to Triple(3000L, 20L, 10L),
        )
        val extended = fixture.readLines().map { line ->
            val caseId = Regex("\"caseId\":\"([^\"]+)\"").find(line)!!.groupValues[1]
            val generateStart = Regex("\"generateStartMs\":(\\d+)").find(line)!!.groupValues[1].toLong()
            val (assessment, startBefore, decidedBefore) = legs.getValue(caseId)
            line.dropLast(1) + ",\"assessmentMs\":$assessment,\"routeStartMs\":${generateStart - startBefore}," +
                "\"routeDecidedMs\":${generateStart - decidedBefore}}"
        }
        val report = report(extended)
        // Routing is measured on every measurable row, the text-less one included.
        assertEquals(10L, report.routingP50Ms)
        assertEquals(10L, report.routingP95Ms)
        assertEquals(2000L, report.assessmentP50Ms)
        // opening-001: 1000 + (587 TTFT + 20 routing) = 1607; opening-003: 2000 + (550 + 40) = 2590.
        // The row that never produced text has no first text to wait for and is left out.
        assertEquals(2, report.e2eSamples)
        assertEquals(1607L, report.e2eFirstTextP50Ms)
        assertEquals(2590L, report.e2eFirstTextP95Ms)
        assertEquals(5405L, report.e2eCompleteP50Ms)
        assertEquals(7269L, report.e2eCompleteP95Ms)
        assertTrue("e2e first text p50/p95: 1607 / 2590 ms (n=2)" in report.render())
    }

    @Test
    fun `summary scoring replays rejected text with the assessed black plies`() {
        val history = """[
            {"uci":"e2e4","san":"e4","fenAfter":""},
            {"uci":"e7e5","san":"e5","fenAfter":"","assessment":{
                "cpBefore":0,"cpPlayed":200,"cpBest":0,"cpLoss":200,
                "moveClass":"MISTAKE","motifs":[],"bestMoveSan":"e6"}}
        ]"""
        val row = """{"gameId":"game-001","playerSide":"BLACK","engineDifficultyName":"HARD",
            "pgn":"1. e4 e5","moveHistory":$history,"plies":2,"elapsedMs":10500,"kind":"FellBack",
            "deterministicSummary":"One moment decided this game. [move-2]: You played e5.",
            "modelSummary":"One moment decided this game. [move-2]: You played e5.",
            "validation":{"rawText":"You played e5 at [move-2]. Then [move-9]",
            "validatorInput":"You played e5 at [move-2].","accepted":false}}
        """.filterNot { it == '\n' }
        val path = createTempFile(suffix = ".jsonl").also { it.writeText(row) }
        try {
            val report = scoreSummaryDeviceRun(path)
            assertEquals(1, report.accepted)
            assertEquals(1, report.baselineAccepted)
            assertEquals(1, report.inventedCitationRows)
            assertEquals(listOf("game-001"), report.disagreements)
            assertEquals(10500L, report.p95Ms)
            // kind FellBack with no recorded reason still counts, as Silent.
            assertEquals(mapOf(FallbackUiState.SILENT to 1), report.fallbackUiStates)
        } finally {
            java.nio.file.Files.delete(path)
        }
    }
}
