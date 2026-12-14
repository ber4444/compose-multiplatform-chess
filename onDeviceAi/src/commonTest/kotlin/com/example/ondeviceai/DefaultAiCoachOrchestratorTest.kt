package com.example.ondeviceai

import com.example.ondeviceai.bench.BenchProbe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DefaultAiCoachOrchestratorTest {

    // The deterministic layer supplies both fields; the model only ever rewrites the explanation.
    // A failure therefore has something true to fall back to, which is why there is no retry.
    private val request = MoveCoachRequest(
        moveUci = "g1f3",
        moveDisplay = "Nf3",
        deterministicHeadline = "Good — Nf3",
        deterministicExplanation = "You played Nf3. It develops a piece to an active square.",
        engineDifficultyName = "Medium",
    )

    private fun orchestrator(
        generator: OnDeviceTextGenerator?,
        context: AiContextSnapshot = AiContextSnapshot(
            availableLocalVendors = listOf(VendorRoute.LiteRtLm()),
            isAppForegrounded = true,
            userSetting = AiUserSetting.OFFLINE_ONLY,
        ),
    ) = DefaultAiCoachOrchestrator(
        executor = FakeVendorRouteExecutor(generator),
        contextProvider = { context },
    )

    @Test
    fun `success path returns validated explanation`() = runTest {
        // Prose, not a JSON envelope. The prompt asks for prose (MoveCoachPromptBuilderTest pins
        // that no schema field names appear in it) and runGeneration hands stripCodeFence(raw).trim()
        // straight to the validator — nothing decodes JSON on this path. This case used to feed
        // `{"headline": …, "explanation": …}` and assert only that the result was a Success, which
        // pinned the opposite: that a raw JSON blob is an acceptable coach explanation, renderable
        // verbatim in the panel. Asserting the text is what closes that.
        val prose = "Nf3 develops a knight and supports the centre."
        val gen = FakeTextGenerator(response = prose)
        val result = orchestrator(gen).explainMove(request)
        assertIs<MoveCoachResult.Success>(result)
        assertEquals(prose, result.explanation.explanation)
        // The headline is code-authored whatever the model returns.
        assertEquals(request.deterministicHeadline, result.explanation.headline)
        assertEquals(ExplanationConfidence.HIGH, result.explanation.confidence)
        assertEquals(AiRoute.OnDevice, result.explanation.route)
        assertEquals(1, gen.generateCount)
    }

    @Test
    fun `unavailable model falls back deterministically`() = runTest {
        val gen = FakeTextGenerator(status = AiAvailability.Unavailable)
        val result = orchestrator(gen).explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        assertEquals(AiRoutePolicyDecider.FallbackReason.NoLocalModel, result.reason)
        assertEquals(0, gen.generateCount)
    }

    @Test
    fun `busy model falls back with quota reason`() = runTest {
        val gen = FakeTextGenerator(status = AiAvailability.Busy)
        val result = orchestrator(gen).explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        assertEquals(AiRoutePolicyDecider.FallbackReason.Quota, result.reason)
    }



    @Test
    fun `success path strips a markdown code fence around the prose`() = runTest {
        // Foundation Models wraps its answer in a ```…``` fence unprompted — the prompt never
        // mentions markdown. That was true when the response was JSON and is still true now that it
        // is prose, so the strip stays even though there is no longer anything to parse.
        val gen = FakeTextGenerator(
            response = "```\nNf3 develops a knight and supports the centre.\n```",
        )
        val result = orchestrator(gen).explainMove(request)
        assertIs<MoveCoachResult.Success>(result)
        assertEquals("Nf3 develops a knight and supports the centre.", result.explanation.explanation)
    }

    @Test
    fun `validation failure falls back`() = runTest {
        val gen = FakeTextGenerator()
        // Ungrounded prose: never names Nf3, so the grounding rule rejects it.
        gen.generateInterceptor = { _, _ -> "This move does not mention the move." }
        val result = orchestrator(gen).explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        assertEquals(AiRoutePolicyDecider.FallbackReason.Validation, result.reason)
        assertEquals(1, gen.generateCount)
    }

    @Test
    fun `generator exception falls back rather than throwing`() = runTest {
        val gen = FakeTextGenerator(throwOnGenerate = RuntimeException("boom"))
        val result = orchestrator(gen).explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        val reason = assertIs<AiRoutePolicyDecider.FallbackReason.Other>(result.reason)
        assertTrue(reason.description.contains("generation error"))
    }

    @Test
    fun `null factory result falls back`() = runTest {
        val orchestrator = DefaultAiCoachOrchestrator(
            executor = FakeVendorRouteExecutor(null),
            contextProvider = {
                AiContextSnapshot(
                    availableLocalVendors = listOf(VendorRoute.LiteRtLm()),
                    isAppForegrounded = true,
                )
            },
        )
        val result = orchestrator.explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        assertEquals(AiRoutePolicyDecider.FallbackReason.NoLocalModel, result.reason)
    }

    @Test
    fun `streaming surfaces complete event with success result`() = runTest {
        val gen = FakeTextGenerator().apply {
            chunks = listOf("Nf3 ", "develops ", "a knight.")
            tokenDelayMs = 1
        }
        val events = orchestrator(gen).explainMoveStreaming(request).toListActual()
        assertTrue(events.any { it is MoveCoachEvent.Complete })
        val complete = events.last()
        assertIs<MoveCoachEvent.Complete>(complete)
        assertIs<MoveCoachResult.Success>(complete.result)
    }

    @Test
    fun `backgrounded app falls back without invoking generator`() = runTest {
        val gen = FakeTextGenerator()
        val orchestrator = orchestrator(
            gen,
            context = AiContextSnapshot(
                availableLocalVendors = listOf(VendorRoute.LiteRtLm()),
                isAppForegrounded = false,
                userSetting = AiUserSetting.OFFLINE_ONLY,
            ),
        )
        val result = orchestrator.explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        assertEquals(AiRoutePolicyDecider.FallbackReason.Background, result.reason)
        assertEquals(0, gen.generateCount)
    }

    @Test
    fun `CRITICAL thermal falls back to non-blank deterministic text`() = runTest {
        // B17's hard guarantee, end to end: CRITICAL thermal must never reach the UI as an empty
        // panel. The decider routes it to FallbackReason.Thermal (pinned in
        // AiRoutePolicyDeciderTest) and :app maps that to FallbackPresentation.Silent — but only
        // if there is text to render silently, which is what this asserts.
        val gen = FakeTextGenerator()
        val orchestrator = orchestrator(
            gen,
            context = AiContextSnapshot(
                availableLocalVendors = listOf(VendorRoute.LiteRtLm()),
                isAppForegrounded = true,
                userSetting = AiUserSetting.OFFLINE_ONLY,
                thermalState = ThermalState.CRITICAL,
            ),
        )
        val result = orchestrator.explainMove(request)
        assertIs<MoveCoachResult.FellBack>(result)
        assertEquals(AiRoutePolicyDecider.FallbackReason.Thermal, result.reason)
        assertTrue(result.text.isNotBlank())
        assertEquals(0, gen.generateCount)
    }

    @Test
    fun `always closes generator after success`() = runTest {
        val gen = FakeTextGenerator(response = "Nf3 develops the knight.")
        orchestrator(gen).explainMove(request)
        assertEquals(1, gen.releaseCount)
    }

    @Test
    fun `always closes generator after failure`() = runTest {
        val gen = FakeTextGenerator(throwOnGenerate = RuntimeException("boom"))
        orchestrator(gen).explainMove(request)
        assertEquals(1, gen.releaseCount)
    }

    @Test
    fun `bench probe brackets routing before generation`() = runTest {
        // :evals:scoreDeviceRun reads routing time as routeDecided - routeStart and end-to-end time
        // from routeStart, so the two marks must come before generation starts, in that order.
        val events = mutableListOf<String>()
        val probe = object : BenchProbe {
            override fun onInitStart() { events += "initStart" }
            override fun onInitEnd() { events += "initEnd" }
            override fun onGenerateStart() { events += "generateStart" }
            override fun onFirstToken() { if ("firstToken" !in events) events += "firstToken" }
            override fun onGenerateComplete(tokenCount: Int) { events += "complete" }
            override fun onFallback(reason: AiRoutePolicyDecider.FallbackReason) { events += "fallback" }
            override fun onRouteStart() { events += "routeStart" }
            override fun onRouteDecided() { events += "routeDecided" }
        }
        val orchestrator = DefaultAiCoachOrchestrator(
            executor = FakeVendorRouteExecutor(FakeTextGenerator(response = "Nf3 develops a knight and supports the centre.")),
            contextProvider = {
                AiContextSnapshot(
                    availableLocalVendors = listOf(VendorRoute.LiteRtLm()),
                    isAppForegrounded = true,
                    userSetting = AiUserSetting.OFFLINE_ONLY,
                )
            },
            benchProbe = probe,
        )
        assertIs<MoveCoachResult.Success>(orchestrator.explainMove(request))
        assertEquals(listOf("routeStart", "routeDecided", "generateStart"), events.take(3))
    }

    @Test
    fun `a validator veto names its rule to the probe before the fallback`() = runTest {
        // The iOS telemetry reduces this reason to a fixed rule name; without the hook, a phone's
        // report could say only "validation", which is every rule at once.
        val events = mutableListOf<String>()
        val probe = object : BenchProbe {
            override fun onInitStart() = Unit
            override fun onInitEnd() = Unit
            override fun onGenerateStart() = Unit
            override fun onFirstToken() = Unit
            override fun onGenerateComplete(tokenCount: Int) = Unit
            override fun onFallback(reason: AiRoutePolicyDecider.FallbackReason) { events += "fallback:$reason" }
            override fun onValidationRejected(reason: String) { events += "rejected:$reason" }
        }
        val orchestrator = DefaultAiCoachOrchestrator(
            executor = FakeVendorRouteExecutor(FakeTextGenerator(response = "")),
            contextProvider = {
                AiContextSnapshot(
                    availableLocalVendors = listOf(VendorRoute.LiteRtLm()),
                    isAppForegrounded = true,
                    userSetting = AiUserSetting.OFFLINE_ONLY,
                )
            },
            benchProbe = probe,
        )
        assertIs<MoveCoachResult.FellBack>(orchestrator.explainMove(request))
        assertEquals(listOf("rejected:empty response", "fallback:${AiRoutePolicyDecider.FallbackReason.Validation}"), events)
    }
}

private suspend fun <T> Flow<T>.toListActual(): List<T> {
    val out = mutableListOf<T>()
    collect { out += it }
    return out
}
