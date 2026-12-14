package com.example.coachapi

import kotlinx.serialization.Serializable

/**
 * One anonymous performance report from a build that runs an on-device model for the Move Coach,
 * posted to `POST /v1/telemetry/move-coach`.
 *
 * **What is deliberately not here** is the point of the type: no install or device identifier, no
 * position, move, or game, and none of the coach's text. The privacy policy lists exactly these
 * fields, so adding one means changing the policy in the same commit. The server keeps no IP with a
 * report.
 *
 * Sent by the iOS App Store and TestFlight builds and the Android Play Store install, when they run
 * the model; debug builds only on request, and never with *Use AI features* off (see
 * `shouldSendCoachTelemetry` on iOS and `shouldSendAndroidCoachTelemetry` on Android).
 *
 * The *shape* of each request is reported, never its content: step names from a fixed vocabulary,
 * durations, counts and the name of the validator rule that refused an answer.
 */
@Serializable
data class MoveCoachTelemetryReport(
    /** [EVENT_LAUNCH] once per launch with the model check's result, or [EVENT_MOVE] per coached move. */
    val event: String,
    /** `ios` today. */
    val platform: String,
    /** Marketing version and build number, e.g. `1.4 (57)`. */
    val appVersion: String,
    /** OS version, e.g. `26.2`. */
    val osVersion: String,
    /** Hardware model, e.g. `iPhone17,1`: on-device latency depends on the chip more than anything. */
    val deviceModel: String,
    /** `app-store`, `testflight` or `debug`. */
    val distribution: String,
    /** The vendor route, e.g. `apple-foundation-models`. */
    val route: String,
    /**
     * For [EVENT_LAUNCH]: `model-available` or `model-unavailable`.
     * For [EVENT_MOVE]: `shown` (the model's text reached the panel), `fallback` (the
     * deterministic line was shown instead, see [fallbackReason]), `failed`, or `cancelled`
     * (the player moved on, or switched the coach off, before an answer arrived).
     */
    val outcome: String,
    /** A fixed slug (`validation`, `timeout`, `no-local-model`, …), never free text from a model. */
    val fallbackReason: String? = null,
    /** From the coached move being handed to the coach to the panel's final text. */
    val waitMs: Long? = null,
    /** The model's own time to its first token, when it produced one. */
    val modelFirstTokenMs: Long? = null,
    /** The model's own generation time, when it finished. */
    val modelCompleteMs: Long? = null,
    /** True for the first coached move of a launch, which pays the model's cold start. */
    val firstOfLaunch: Boolean = false,
    /** Context snapshot plus the route decision. */
    val routeMs: Long? = null,
    /** Whitespace-separated words the model produced (its own count when it reports one). */
    val tokenCount: Int? = null,
    /** Length of the model's answer before validation. The answer itself never leaves the phone. */
    val answerChars: Int? = null,
    /** The validator rule that refused the answer, as a fixed slug (`echoed-prompt`, …). */
    val rejectedRule: String? = null,
    /**
     * The request's steps in order, from a fixed vocabulary: `route-start`, `route-decided`,
     * `generate-start`, `first-token`, `generate-complete`, `validation-rejected`, `fallback`.
     */
    val steps: List<String> = emptyList(),
) {
    companion object {
        const val EVENT_LAUNCH: String = "launch"
        const val EVENT_MOVE: String = "move"
    }
}
