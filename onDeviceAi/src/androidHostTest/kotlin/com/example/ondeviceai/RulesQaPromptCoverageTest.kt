package com.example.ondeviceai

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Runs every covered benchmark question through the real BM25 lookup and the real answerer, and checks
 * that the rule which answers it is in the prompt the model gets. Only the model is faked.
 */
class RulesQaPromptCoverageTest {

    private val lookupTool = createBundledRuleLookupTool()

    @Test
    fun `the expected passage reaches the prompt for every covered benchmark question`() = runTest {
        val covered = coveredQuestions()
        assertEquals("covered benchmark questions", 34, covered.size)

        val missing = covered.filterNot { (question, expectedId) ->
            val passage = requireNotNull(rulePassageForId(expectedId)) { "$expectedId is not in the corpus" }
            // The whole line, not just the id: the prompt's example also names a retrieved id.
            "[${passage.id}] ${passage.title}: ${passage.text}" in promptFor(question)
        }

        assertEquals(KNOWN_MISSES, missing.toMap())
    }

    private suspend fun promptFor(question: String): String {
        val requests = mutableListOf<AiGenerationRequest>()
        val generator = mockk<OnDeviceTextGenerator>()
        coEvery { generator.status() } returns AiAvailability.Available
        every { generator.generate(capture(requests)) } returns flowOf(AiTokenOrFinal.Token("An answer."))
        coEvery { generator.release() } returns Unit
        val executor = mockk<AiRouteExecutor>()
        coEvery { executor.execute(any()) } returns generator

        OnDeviceRulesQaAnswerer(executor, lookupTool).answer(question, VendorRoute.MlKitPrompt())
        // No request means nothing was retrieved, which is a miss like any other.
        return requests.singleOrNull()?.userPrompt.orEmpty()
    }

    private fun coveredQuestions(): List<Pair<String, String>> =
        Json.parseToJsonElement(File("../tools/rules_qa_fixtures.json").readText()).jsonArray.mapNotNull { row ->
            val fixture = row.jsonObject
            fixture.getValue("expectedPassageId").jsonPrimitive.contentOrNull
                ?.let { fixture.getValue("question").jsonPrimitive.content to it }
        }

    private companion object {
        /**
         * Questions whose rule BM25 leaves out of its top four, with that rule's id. A new miss is a
         * regression. If one of these starts to pass, remove it so that it stays fixed.
         */
        val KNOWN_MISSES = mapOf(
            "Do I actually take their king to win?" to "board-goal",
            "Can a knight hop out from behind its own pawns?" to "knight-movement",
        )
    }
}
