package com.example.myapplication.movecoach

import com.example.ondeviceai.AiRoutePolicyDecider

/** How one model-backed coach request ended, as [MoveCoachManager] saw it. */
enum class CoachRunOutcome(val slug: String) {
    /** The model's text reached the panel. */
    SHOWN("shown"),
    /** The deterministic line was shown instead; [CoachRun.fallbackReason] says why. */
    FALLBACK("fallback"),
    FAILED("failed"),
    /** Superseded by the next move, or the coach was switched off, before an answer arrived. */
    CANCELLED("cancelled"),
}

/**
 * The measurements of one coach request that ran through an orchestrator. Deterministic-only
 * builds produce none: there is nothing to time.
 *
 * Holds no text and no position, so a [CoachRunReporter] cannot leak either even by mistake.
 */
data class CoachRun(
    val outcome: CoachRunOutcome,
    /** A fixed slug from [fallbackSlug], or null unless [outcome] is [CoachRunOutcome.FALLBACK]. */
    val fallbackReason: String?,
    /** From [MoveCoachManager] starting the request to it ending, whichever way it ended. */
    val waitMs: Long,
    val modelFirstTokenMs: Long?,
    val modelCompleteMs: Long?,
    /** The first request of this manager's lifetime, which pays the model's cold start. */
    val firstOfLaunch: Boolean,
)

/** Receives one [CoachRun] per model-backed coach request. Must not block: it is called inline. */
fun interface CoachRunReporter {
    fun report(run: CoachRun)
}

/**
 * A stable, content-free slug for a fallback reason.
 *
 * [AiRoutePolicyDecider.FallbackReason.Other] carries free text, which can include an exception
 * message from the platform model. Only the part before the first colon survives (the orchestrator
 * writes `"generation error: …"`, `"availability error: …"`), lower-cased and capped, so nothing a
 * model or an exception wrote leaves the device.
 */
internal fun fallbackSlug(reason: AiRoutePolicyDecider.FallbackReason): String = when (reason) {
    AiRoutePolicyDecider.FallbackReason.NoLocalModel -> "no-local-model"
    AiRoutePolicyDecider.FallbackReason.NoNetwork -> "no-network"
    AiRoutePolicyDecider.FallbackReason.NoRoute -> "no-route"
    AiRoutePolicyDecider.FallbackReason.Background -> "background"
    AiRoutePolicyDecider.FallbackReason.Thermal -> "thermal"
    AiRoutePolicyDecider.FallbackReason.Quota -> "quota"
    AiRoutePolicyDecider.FallbackReason.Validation -> "validation"
    AiRoutePolicyDecider.FallbackReason.Timeout -> "timeout"
    is AiRoutePolicyDecider.FallbackReason.Other ->
        "other:" + reason.message.substringBefore(':').trim().lowercase()
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .take(MAX_OTHER_SLUG_CHARS)
}

private const val MAX_OTHER_SLUG_CHARS = 32
