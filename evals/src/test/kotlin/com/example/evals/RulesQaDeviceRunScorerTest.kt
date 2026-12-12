package com.example.evals

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RulesQaDeviceRunScorerTest {
    @Test
    fun `reports out of corpus retrieval and invented model citations independently`() {
        val path = Files.createTempFile("rules-qa", ".jsonl")
        try {
            Files.writeString(path, """
                {"question":"Only kings?","expectedPassageId":"draw-dead-position","retrievedPassageId":"draw-dead-position","modelAnswer":"Draw [draw-dead-position].","modelPassageIds":["draw-dead-position"],"citedPassageIds":["draw-dead-position"],"kind":"Model","elapsedMs":1000}
                {"question":"What rating?","expectedPassageId":null,"retrievedPassageId":"initial-position","modelAnswer":"Unverified [ranking].","modelPassageIds":["initial-position"],"citedPassageIds":["ranking"],"kind":"Grounded","fallbackReason":"invalid citation","elapsedMs":20000}
            """.trimIndent())
            val report = scoreRulesQaDeviceRun(path)
            assertEquals(1, report.inCorpusHits)
            assertEquals(listOf("What rating?"), report.outOfCorpusHits)
            assertEquals(listOf("What rating?"), report.inventedCitations)
            assertEquals(1, report.rescued)
            assertEquals(20000L, report.p95Ms)
            assertEquals(mapOf(FallbackUiState.SILENT to 1), report.fallbackUiStates)
        } finally {
            Files.delete(path)
        }
    }

    @Test
    fun `re-validates model answers for contradictions of the passages they were given`() {
        val path = Files.createTempFile("rules-qa", ".jsonl")
        try {
            Files.writeString(path, """
                {"question":"Second queen?","expectedPassageId":"promotion","retrievedPassageId":"promotion","modelAnswer":"No. You cannot have a second queen. [promotion]","modelPassageIds":["promotion","initial-position"],"citedPassageIds":["promotion"],"kind":"Model","elapsedMs":4000}
                {"question":"Who starts?","expectedPassageId":"initial-position","retrievedPassageId":"initial-position","modelAnswer":"White moves first. [initial-position]","modelPassageIds":["initial-position"],"citedPassageIds":["initial-position"],"kind":"Model","elapsedMs":3000}
            """.trimIndent())
            val report = scoreRulesQaDeviceRun(path)
            assertEquals(1, report.contradictions.size)
            assertTrue(report.contradictions.single().startsWith("Second queen? — contradicts [promotion]"))
            assertTrue("contradictions:   1/2" in report.render(path.toString()))
        } finally {
            Files.delete(path)
        }
    }
}
