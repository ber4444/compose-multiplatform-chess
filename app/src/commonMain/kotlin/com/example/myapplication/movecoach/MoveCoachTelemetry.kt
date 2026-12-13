package com.example.myapplication.movecoach

import co.touchlab.kermit.Logger
import com.example.coachapi.MoveCoachTelemetryReport
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The fixed, non-identifying facts every [MoveCoachTelemetryReport] from this install carries. */
data class TelemetryBuild(
    val platform: String,
    val appVersion: String,
    val osVersion: String,
    val deviceModel: String,
    val distribution: String,
    val route: String,
)

/**
 * Posts [MoveCoachTelemetryReport]s to the coach server's `POST /v1/telemetry/move-coach`, so the
 * owner can see how an on-device model performs on phones nobody on the team has.
 *
 * Fire-and-forget: a failed or slow post is dropped, never retried, and never surfaces to the
 * player. [isAllowed] is read **at send time**, not when the report was built, because a request
 * can end *after* the player switched the AI features off (switching them off is itself what
 * cancels it), and the privacy policy promises nothing is sent with them off.
 */
class MoveCoachTelemetry(
    private val httpClient: HttpClient,
    baseUrl: String,
    private val build: TelemetryBuild,
    private val scope: CoroutineScope,
    private val isAllowed: () -> Boolean,
    /** Hand this to the orchestrator as its `benchProbe`: it supplies each report's flow shape. */
    val flowRecorder: CoachFlowRecorder = CoachFlowRecorder(),
    private val logger: Logger = Logger.withTag("MoveCoachTelemetry"),
) : CoachRunReporter {
    private val endpoint = "${baseUrl.trimEnd('/')}/v1/telemetry/move-coach"

    init {
        require(baseUrl.isNotBlank()) { "telemetry base URL must not be blank" }
    }

    /** Once per launch: whether the model check found a usable model on this phone. */
    fun reportLaunch(modelAvailable: Boolean): Job? = send(
        report(
            event = MoveCoachTelemetryReport.EVENT_LAUNCH,
            outcome = if (modelAvailable) OUTCOME_MODEL_AVAILABLE else OUTCOME_MODEL_UNAVAILABLE,
        ),
    )

    override fun report(run: CoachRun) {
        // A cancelled request may already share the recorder with the next one (see
        // CoachFlowRecorder), so its report carries the outcome and wait only.
        val shape = if (run.outcome == CoachRunOutcome.CANCELLED) CoachFlowShape() else flowRecorder.current
        send(
            report(
                event = MoveCoachTelemetryReport.EVENT_MOVE,
                outcome = run.outcome.slug,
                fallbackReason = run.fallbackReason,
                waitMs = run.waitMs,
                modelFirstTokenMs = shape.modelFirstTokenMs ?: run.modelFirstTokenMs,
                modelCompleteMs = shape.modelCompleteMs ?: run.modelCompleteMs,
                firstOfLaunch = run.firstOfLaunch,
                shape = shape,
            ),
        )
    }

    private fun report(
        event: String,
        outcome: String,
        fallbackReason: String? = null,
        waitMs: Long? = null,
        modelFirstTokenMs: Long? = null,
        modelCompleteMs: Long? = null,
        firstOfLaunch: Boolean = false,
        shape: CoachFlowShape = CoachFlowShape(),
    ) = MoveCoachTelemetryReport(
        event = event,
        platform = build.platform,
        appVersion = build.appVersion,
        osVersion = build.osVersion,
        deviceModel = build.deviceModel,
        distribution = build.distribution,
        route = build.route,
        outcome = outcome,
        fallbackReason = fallbackReason,
        waitMs = waitMs,
        modelFirstTokenMs = modelFirstTokenMs,
        modelCompleteMs = modelCompleteMs,
        firstOfLaunch = firstOfLaunch,
        routeMs = shape.routeMs,
        tokenCount = shape.tokenCount,
        answerChars = shape.answerChars,
        rejectedRule = shape.rejectedRule,
        steps = shape.steps,
    )

    private fun send(report: MoveCoachTelemetryReport): Job? {
        if (!isAllowed()) return null
        return scope.launch {
            runCatching {
                httpClient.post(endpoint) {
                    contentType(ContentType.Application.Json)
                    setBody(report)
                }
            }.onFailure { logger.d { "telemetry post dropped: ${it.message}" } }
        }
    }

    companion object {
        const val OUTCOME_MODEL_AVAILABLE: String = "model-available"
        const val OUTCOME_MODEL_UNAVAILABLE: String = "model-unavailable"
    }
}
