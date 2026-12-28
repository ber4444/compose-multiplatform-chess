package com.example.myapplication.movecoach

import com.example.ondeviceai.AiRoutePolicyDecider
import com.example.ondeviceai.bench.BenchProbe
import kotlin.concurrent.Volatile
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The shape of one coach request: which steps ran, how long they took, how much the model wrote,
 * and which validator rule refused it. Never the text, the position or the move.
 */
data class CoachFlowShape(
    val steps: List<String> = emptyList(),
    val routeMs: Long? = null,
    val modelFirstTokenMs: Long? = null,
    val modelCompleteMs: Long? = null,
    val tokenCount: Int? = null,
    val answerChars: Int? = null,
    val rejectedRule: String? = null,
)

/**
 * A [BenchProbe] that records [CoachFlowShape] for the request in flight, for the telemetry to
 * attach to that request's report.
 *
 * The orchestrator calls a probe from inside the request's own flow, so every callback for a
 * request lands before that request's result reaches [MoveCoachManager]. Reading [current] there
 * therefore reads that request. The one exception is a request that was cancelled while the next
 * one had already started, which is why cancelled reports carry no shape.
 *
 * Text arrives only in [onRawOutput], and only its length is kept.
 */
class CoachFlowRecorder(private val timeSource: TimeSource = TimeSource.Monotonic) : BenchProbe {
    @Volatile
    private var state = Recording()

    val current: CoachFlowShape get() = state.shape

    override fun onRouteStart() {
        state = Recording(routeStart = timeSource.markNow()).step(STEP_ROUTE_START)
    }

    override fun onRouteDecided() = update { r ->
        r.step(STEP_ROUTE_DECIDED).withShape { copy(routeMs = r.routeStart?.elapsedNow()?.inWholeMilliseconds) }
    }

    override fun onGenerateStart() = update { r -> r.copy(generateStart = timeSource.markNow()).step(STEP_GENERATE_START) }

    override fun onFirstToken() = update { r ->
        r.step(STEP_FIRST_TOKEN).withShape { copy(modelFirstTokenMs = r.generateStart?.elapsedNow()?.inWholeMilliseconds) }
    }

    override fun onGenerateComplete(tokenCount: Int) = update { r ->
        r.step(STEP_GENERATE_COMPLETE).withShape {
            copy(modelCompleteMs = r.generateStart?.elapsedNow()?.inWholeMilliseconds, tokenCount = tokenCount)
        }
    }

    override fun onRawOutput(text: String) = update { r -> r.withShape { copy(answerChars = text.length) } }

    override fun onValidationRejected(reason: String) = update { r ->
        r.step(STEP_VALIDATION_REJECTED).withShape { copy(rejectedRule = validationRuleSlug(reason)) }
    }

    override fun onFallback(reason: AiRoutePolicyDecider.FallbackReason) = update { r -> r.step(STEP_FALLBACK) }

    override fun onInitStart() = Unit
    override fun onInitEnd() = Unit

    private inline fun update(change: (Recording) -> Recording) {
        state = change(state)
    }

    private data class Recording(
        val routeStart: TimeMark? = null,
        val generateStart: TimeMark? = null,
        val shape: CoachFlowShape = CoachFlowShape(),
    ) {
        /** The first occurrence of each step only (the first-token callback fires once per token). */
        fun step(name: String): Recording =
            if (name in shape.steps || shape.steps.size >= MAX_STEPS) this
            else copy(shape = shape.copy(steps = shape.steps + name))

        fun withShape(change: CoachFlowShape.() -> CoachFlowShape) = copy(shape = shape.change())
    }

    companion object {
        const val STEP_ROUTE_START = "route-start"
        const val STEP_ROUTE_DECIDED = "route-decided"
        const val STEP_GENERATE_START = "generate-start"
        const val STEP_FIRST_TOKEN = "first-token"
        const val STEP_GENERATE_COMPLETE = "generate-complete"
        const val STEP_VALIDATION_REJECTED = "validation-rejected"
        const val STEP_FALLBACK = "fallback"
        private const val MAX_STEPS = 12
    }
}

/**
 * Reduces a `MoveCoachResponseValidator` reason to a fixed rule name.
 *
 * Several reasons quote part of the answer ("named a piece other than the one moved: bishop",
 * "unsupported claim: opens the e-file"), so the reason itself never leaves the phone; only the
 * slug of the rule it starts with. A reason this table does not know becomes `unrecognised`, which
 * is the signal to add a row here when a new validator rule lands.
 */
internal fun validationRuleSlug(reason: String): String {
    val r = reason.lowercase()
    return when {
        r.startsWith("empty response") -> "empty"
        r.startsWith("model spent its entire budget") -> "reasoning-only"
        r.startsWith("no complete sentence fits") -> "too-long"
        r.startsWith("forbidden phrase") -> "forbidden-phrase"
        r.startsWith("echoed a prompt example") -> "echoed-example"
        r.startsWith("echoed the prompt") -> "echoed-prompt"
        r.startsWith("response is not grounded") -> "ungrounded"
        r.startsWith("restates the move") -> "restates-move"
        r.startsWith("unsupported claim: mate") -> "claim-mate"
        r.startsWith("unsupported claim: check") -> "claim-check"
        r.startsWith("unsupported claim: capture") -> "claim-capture"
        r.startsWith("unsupported claim: opens the") && r.endsWith("-file") -> "claim-open-file"
        r.startsWith("unsupported claim: opens the") && r.endsWith("diagonal") -> "claim-diagonal"
        r.startsWith("unsupported claim: center") -> "claim-center"
        r.startsWith("named a piece other than") -> "piece-type"
        r.startsWith("explains why the engine's move was better") -> "explains-better"
        r.startsWith("calls the engine's alternative the next move") -> "next-move"
        r.startsWith("ranks the engine's alternative") -> "ranked-alternative"
        r.startsWith("claims a tactic") -> "tactic-claim"
        r.startsWith("attributes your own hanging piece") -> "weakness-owner"
        r.startsWith("move-class word contradicts") -> "move-class-word"
        r.startsWith("says the engine ranked the move first") -> "engine-top-choice"
        r.startsWith("reads the engine's better move") -> "better-as-reply"
        else -> "unrecognised"
    }
}
