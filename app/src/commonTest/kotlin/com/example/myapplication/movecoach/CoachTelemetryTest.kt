package com.example.myapplication.movecoach

import com.example.coachapi.MoveCoachTelemetryReport
import com.example.myapplication.GameViewModel
import com.example.myapplication.MoveAssessment
import com.example.myapplication.MoveClass
import com.example.myapplication.MoveRecord
import com.example.ondeviceai.AiCoachOrchestrator
import com.example.ondeviceai.AiInferenceMetrics
import com.example.ondeviceai.AiRoute
import com.example.ondeviceai.AiRoutePolicyDecider
import com.example.ondeviceai.ExplanationConfidence
import com.example.ondeviceai.MoveCoachEvent
import com.example.ondeviceai.MoveCoachExplanation
import com.example.ondeviceai.MoveCoachRequest
import com.example.ondeviceai.MoveCoachResponseValidator
import com.example.ondeviceai.MoveCoachResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WAIT_MS = 5_000L

/**
 * The iOS Move Coach reports how the on-device model performs on strangers' phones. These pin the
 * two promises that make that acceptable: a report says how a request *went*, never what it *said*,
 * and nothing is sent once the player has switched the AI features off.
 */
class CoachTelemetryTest {

    private fun record() = MoveRecord(
        uci = "g1f3",
        san = "Nf3",
        fenAfter = "",
        assessment = MoveAssessment(0, -40, 0, 40, MoveClass.INACCURACY, listOf("development")),
    )

    private fun success(text: String) = MoveCoachResult.Success(
        MoveCoachExplanation(
            headline = "h",
            explanation = text,
            confidence = ExplanationConfidence.HIGH,
            route = AiRoute.OnDevice,
            metrics = AiInferenceMetrics(firstTokenMs = 120, completeMs = 640, tokenCount = 18, route = AiRoute.OnDevice),
        ),
    )

    private fun orchestrator(flowFor: () -> Flow<MoveCoachEvent>) = object : AiCoachOrchestrator {
        override suspend fun explainMove(request: MoveCoachRequest): MoveCoachResult = error("unused")
        override fun explainMoveStreaming(request: MoveCoachRequest): Flow<MoveCoachEvent> = flowFor()
    }

    private suspend fun <T> Channel<T>.next(): T =
        withContext(Dispatchers.Default) { withTimeout(WAIT_MS) { receive() } }

    private suspend fun <T> Channel<T>.none(): Boolean =
        withContext(Dispatchers.Default) { withTimeoutOrNull(300) { receive() } } == null

    @Test
    fun `each model-backed request is reported once and only the first counts as cold`() = runTest {
        val vm = GameViewModel().apply { aiCoachEnabled = true }
        val runs = Channel<CoachRun>(Channel.UNLIMITED)
        val manager = MoveCoachManager(vm)
        manager.attachCoachOrchestrator(
            orchestrator { flowOf(MoveCoachEvent.Complete(success("Nf3 develops a knight."))) },
            runReporter = { runs.trySend(it) },
        )

        vm.onMoveCoached?.invoke("", record())
        val first = runs.next()
        vm.onMoveCoached?.invoke("", record())
        val second = runs.next()

        assertEquals(CoachRunOutcome.SHOWN, first.outcome)
        assertTrue(first.firstOfLaunch)
        assertFalse(second.firstOfLaunch)
        assertEquals(120L, first.modelFirstTokenMs)
        assertEquals(640L, first.modelCompleteMs)
        assertTrue(runs.none(), "one report per request")
        manager.close()
        vm.close()
    }

    @Test
    fun `a fallback is reported with a fixed slug rather than the reason's free text`() = runTest {
        val vm = GameViewModel().apply { aiCoachEnabled = true }
        val runs = Channel<CoachRun>(Channel.UNLIMITED)
        val manager = MoveCoachManager(vm)
        val reason = AiRoutePolicyDecider.FallbackReason.Other("generation error: model said Nf3 is great")
        manager.attachCoachOrchestrator(
            orchestrator { flowOf(MoveCoachEvent.Complete(MoveCoachResult.FellBack("h e", reason))) },
            runReporter = { runs.trySend(it) },
        )

        vm.onMoveCoached?.invoke("", record())
        val run = runs.next()

        assertEquals(CoachRunOutcome.FALLBACK, run.outcome)
        assertEquals("other:generation-error", run.fallbackReason)
        manager.close()
        vm.close()
    }

    @Test
    fun `a request superseded before it answers is reported as cancelled`() = runTest {
        val vm = GameViewModel().apply { aiCoachEnabled = true }
        val runs = Channel<CoachRun>(Channel.UNLIMITED)
        val started = Channel<Unit>(Channel.UNLIMITED)
        val manager = MoveCoachManager(vm)
        manager.attachCoachOrchestrator(
            orchestrator { flow { started.trySend(Unit); awaitCancellation() } },
            runReporter = { runs.trySend(it) },
        )

        vm.onMoveCoached?.invoke("", record())
        started.next()
        manager.hideWindow()

        assertEquals(CoachRunOutcome.CANCELLED, runs.next().outcome)
        manager.close()
        vm.close()
    }

    @Test
    fun `the deterministic coach reports nothing`() = runTest {
        val vm = GameViewModel().apply { aiCoachEnabled = true }
        val runs = Channel<CoachRun>(Channel.UNLIMITED)
        val manager = MoveCoachManager(vm)
        manager.attachCoachOrchestrator(null, runReporter = { runs.trySend(it) })

        vm.onMoveCoached?.invoke("", record())

        assertTrue(runs.none())
        manager.close()
        vm.close()
    }

    private class Posted {
        val bodies = Channel<String>(Channel.UNLIMITED)
        val engine = MockEngine { request ->
            bodies.trySend((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
            respond("", HttpStatusCode.NoContent)
        }
        val client = HttpClient(engine) { install(ContentNegotiation) { json() } }
    }

    private fun telemetry(posted: Posted, scope: CoroutineScope, allowed: () -> Boolean = { true }) = MoveCoachTelemetry(
        httpClient = posted.client,
        baseUrl = "https://coach.test",
        build = TelemetryBuild("ios", "1.4 (57)", "26.2", "iPhone17,1", "app-store", "apple-foundation-models"),
        scope = scope,
        isAllowed = allowed,
    )

    @Test
    fun `a report carries the flow's shape and none of its text`() = runTest {
        val posted = Posted()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val telemetry = telemetry(posted, scope)
        val answer = "Nf3 develops the knight toward the centre and eyes e5."
        telemetry.flowRecorder.apply {
            onRouteStart()
            onRouteDecided()
            onGenerateStart()
            onFirstToken()
            onFirstToken()
            onGenerateComplete(tokenCount = 11)
            onRawOutput(answer)
            onValidationRejected("named a piece other than the one moved: bishop")
            onFallback(AiRoutePolicyDecider.FallbackReason.Validation)
        }

        telemetry.report(CoachRun(CoachRunOutcome.FALLBACK, "validation", 900, null, null, firstOfLaunch = true))
        val body = posted.bodies.next()
        val report = Json.decodeFromString<MoveCoachTelemetryReport>(body)

        assertEquals(
            listOf("route-start", "route-decided", "generate-start", "first-token", "generate-complete", "validation-rejected", "fallback"),
            report.steps,
        )
        assertEquals("piece-type", report.rejectedRule)
        assertEquals(answer.length, report.answerChars)
        assertEquals(11, report.tokenCount)
        assertEquals("app-store", report.distribution)
        assertFalse("knight" in body || "bishop" in body || "Nf3" in body, "no answer or reason text may leave the phone: $body")
        scope.cancel()
    }

    @Test
    fun `nothing is sent once the AI features are off even for a request that ends afterwards`() = runTest {
        val posted = Posted()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var allowed = true
        val telemetry = telemetry(posted, scope) { allowed }

        allowed = false
        telemetry.report(CoachRun(CoachRunOutcome.CANCELLED, null, 300, null, null, firstOfLaunch = false))
        assertNull(telemetry.reportLaunch(modelAvailable = true))

        assertTrue(posted.bodies.none())
        scope.cancel()
    }

    @Test
    fun `a cancelled report carries no shape because it may already be the next request's`() = runTest {
        val posted = Posted()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val telemetry = telemetry(posted, scope)
        telemetry.flowRecorder.onRouteStart()

        telemetry.report(CoachRun(CoachRunOutcome.CANCELLED, null, 300, null, null, firstOfLaunch = false))
        val report = Json.decodeFromString<MoveCoachTelemetryReport>(posted.bodies.next())

        assertEquals("cancelled", report.outcome)
        assertTrue(report.steps.isEmpty())
        scope.cancel()
    }

    @Test
    fun `validator reasons reduce to rule names including ones quoting the answer`() {
        val request = MoveCoachRequest(
            moveUci = "g1f3",
            moveDisplay = "Nf3",
            deterministicHeadline = "Inaccuracy — Nf3",
            deterministicExplanation = "Nf3 lowered your winning chances by 4%.",
            engineDifficultyName = "MEDIUM",
        )
        val empty = MoveCoachResponseValidator.validate("", request) as MoveCoachResponseValidator.Result.Invalid
        assertEquals("empty", validationRuleSlug(empty.reason))

        mapOf(
            "named a piece other than the one moved: bishop" to "piece-type",
            "unsupported claim: opens the e-file" to "claim-open-file",
            "unsupported claim: opens the a1-h8 diagonal" to "claim-diagonal",
            "move-class word contradicts the assessment: 'mistake' for blunder" to "move-class-word",
            "echoed the prompt instead of answering it" to "echoed-prompt",
            "forbidden phrase: as an ai" to "forbidden-phrase",
            "says the engine ranked the move first, when it preferred another move" to "engine-top-choice",
            "unsupported claim: center control" to "claim-center",
            "unsupported claim: center control given up" to "claim-center",
            "reads the engine's better move as the opponent's reply" to "better-as-reply",
            "a rule added next month" to "unrecognised",
        ).forEach { (reason, slug) -> assertEquals(slug, validationRuleSlug(reason), reason) }
    }

    @Test
    fun `other fallback reasons keep only their fixed prefix`() {
        assertEquals("timeout", fallbackSlug(AiRoutePolicyDecider.FallbackReason.Timeout))
        assertEquals(
            "other:availability-error",
            fallbackSlug(AiRoutePolicyDecider.FallbackReason.Other("Availability error: device said no")),
        )
    }
}
