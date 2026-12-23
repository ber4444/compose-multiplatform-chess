package com.example.ondeviceai

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceRulesQaAnswererTest {

    private val question = "When is a game drawn?"
    private val draw = RulePassage("draw", "Draw", "A game is drawn when neither player can win.")

    private val lookupTool = mockk<RuleLookupTool>()
    private val executor = mockk<AiRouteExecutor>()
    private val generator = mockk<OnDeviceTextGenerator>()
    private val requests = mutableListOf<AiGenerationRequest>()
    private val answerer = OnDeviceRulesQaAnswerer(executor, lookupTool)

    private fun givenModelSays(output: Flow<AiTokenOrFinal>, passages: List<RulePassage> = listOf(draw)) {
        coEvery { lookupTool.lookup(question) } returns passages
        coEvery { executor.execute(any()) } returns generator
        coEvery { generator.status() } returns AiAvailability.Available
        every { generator.generate(capture(requests)) } returns output
        coEvery { generator.release() } returns Unit
    }

    private suspend fun answer() = answerer.answer(question, VendorRoute.MlKitPrompt())

    @Test
    fun `one lookup and one model turn produce the cited answer`() = runTest {
        givenModelSays(flowOf(AiTokenOrFinal.Token("It is a draw [draw].")))

        val output = answer()

        assertEquals("It is a draw [draw].", output.text)
        assertEquals(listOf("draw"), output.retrievedPassageIds)
        coVerify(exactly = 1) { lookupTool.lookup(any()) }
        verify(exactly = 1) { generator.generate(any()) }
        coVerify(exactly = 1) { generator.release() }
    }

    @Test
    fun `the answer turn sees the question's first four passages in order`() = runTest {
        // The right rule was often third or fourth in the November 2026 benchmark, so the cap matters.
        val passages = (1..5).map { RulePassage("rule-$it", "Rule $it", "Text of rule $it.") }
        givenModelSays(flowOf(AiTokenOrFinal.Token("Text of rule 4 applies [rule-4].")), passages)

        val output = answer()

        val expected = listOf("rule-1", "rule-2", "rule-3", "rule-4")
        assertEquals(expected, output.retrievedPassageIds)
        val prompt = requests.single().userPrompt
        val positions = expected.map { prompt.indexOf("[$it] ") }
        assertTrue(positions.all { it >= 0 })
        assertEquals(positions.sorted(), positions)
        assertFalse(prompt.contains("rule-5"))
    }

    @Test
    fun `no retrieved passage answers without loading the model`() = runTest {
        coEvery { lookupTool.lookup(question) } returns emptyList()

        val output = answer()

        assertTrue(output.retrievedPassageIds.isEmpty())
        coVerify(exactly = 0) { executor.execute(any()) }
    }

    @Test
    fun `text repeated in the final event is not doubled`() = runTest {
        givenModelSays(
            flowOf(AiTokenOrFinal.Token("It is a draw [draw]."), AiTokenOrFinal.Final("It is a draw [draw].", mockk())),
        )

        assertEquals("It is a draw [draw].", answer().text)
    }

    @Test
    fun `empty model output falls back to the passage text`() = runTest {
        givenModelSays(flowOf(AiTokenOrFinal.Token("")))

        assertPassageText(answer())
    }

    @Test
    fun `a citation that was not retrieved falls back to the passage text`() = runTest {
        givenModelSays(flowOf(AiTokenOrFinal.Token("It is a draw [fake-id].")))

        assertPassageText(answer())
    }

    @Test
    fun `a timeout falls back to the passage text`() = runTest {
        givenModelSays(
            flow {
                delay(30_000)
                emit(AiTokenOrFinal.Token("It is a draw [draw]."))
            },
        )

        assertPassageText(answer())
        coVerify(exactly = 1) { generator.release() }
    }

    @Test
    fun `a generation error falls back to the passage text`() = runTest {
        givenModelSays(flow { error("AICore refused") })

        assertPassageText(answer())
        coVerify(exactly = 1) { generator.release() }
    }

    /** Retrieval succeeded, so the user gets the rule and never `RulesQaFallback`. */
    private fun assertPassageText(output: RulesQaModelOutput) {
        assertTrue(output.text.contains(draw.text))
        assertEquals(listOf("draw"), output.retrievedPassageIds)
    }
}
