package com.example.evals

import com.example.ondeviceai.AiRoutePolicyDecider.FallbackReason

/**
 * The product state a recorded fallback put on screen: `:app`'s `FallbackPresentation` (Silent /
 * Labeled / Retryable), plus the server's `budget_exhausted` terminal state.
 *
 * A bare fallback count conflates silent deterministic substitutions (no model, validation veto,
 * backgrounded, thermal) with the two the user is told about (quota, timeout). Device runs and the
 * server record the reason as text, so this maps it back.
 */
enum class FallbackUiState(val label: String) {
    SILENT("silent"),
    LABELED("labeled"),
    RETRYABLE("retryable"),
    BUDGET_EXHAUSTED("budget_exhausted"),
}

object FallbackTaxonomy {

    /** Every reason with a fixed description; [FallbackReason.Other] carries free text instead. */
    private val FIXED_REASONS: List<FallbackReason> = listOf(
        FallbackReason.NoLocalModel,
        FallbackReason.NoNetwork,
        FallbackReason.NoRoute,
        FallbackReason.Background,
        FallbackReason.Thermal,
        FallbackReason.Quota,
        FallbackReason.Validation,
        FallbackReason.Timeout,
    )

    /**
     * The [FallbackReason] a recorded string came from. The bench runners write
     * `reason.description`, so the match is exact; anything else — `generation error: …`,
     * `empty question`, `cloud route not supported` — is what the app holds as
     * [FallbackReason.Other].
     */
    fun reasonOf(description: String): FallbackReason {
        val trimmed = description.trim()
        return FIXED_REASONS.firstOrNull { it.description == trimmed } ?: FallbackReason.Other(trimmed)
    }

    /**
     * **Mirrors `FallbackPresentation.of` in `:app`, case for case.** `:evals` cannot depend on the
     * Compose module, so the mapping is restated; the `when` is exhaustive over the sealed class, so
     * a new [FallbackReason] fails to compile here as it does there. Deliberately no keyword
     * matching: a [FallbackReason.Other] whose text says "timeout" is still Silent in the app, and a
     * scorer that called it Retryable would report a state no user saw.
     */
    fun presentationOf(reason: FallbackReason): FallbackUiState = when (reason) {
        FallbackReason.Quota -> FallbackUiState.LABELED
        FallbackReason.Timeout -> FallbackUiState.RETRYABLE
        FallbackReason.NoLocalModel,
        FallbackReason.NoNetwork,
        FallbackReason.NoRoute,
        FallbackReason.Background,
        FallbackReason.Thermal,
        FallbackReason.Validation,
        is FallbackReason.Other,
        -> FallbackUiState.SILENT
    }

    /**
     * The state for a recorded reason. `budget_exhausted` is the server's `finishReason` for a
     * request the daily spend ledger refused, not a [FallbackReason]; it gets its own bucket so an
     * abuse incident does not hide among silent substitutions. A fallback with no recorded reason
     * is counted Silent, which is what `Other` renders as.
     */
    fun classifyReason(reason: String?): FallbackUiState {
        val trimmed = reason?.trim().orEmpty()
        if (trimmed.isEmpty()) return FallbackUiState.SILENT
        if (trimmed == BUDGET_EXHAUSTED) return FallbackUiState.BUDGET_EXHAUSTED
        return presentationOf(reasonOf(trimmed))
    }

    fun countStates(reasons: Iterable<String?>): Map<FallbackUiState, Int> =
        reasons.groupingBy(::classifyReason).eachCount()

    /** `"silent=2, labeled=1"` in enum order, or `"none"`. */
    fun render(states: Map<FallbackUiState, Int>): String =
        FallbackUiState.entries.filter { (states[it] ?: 0) > 0 }
            .joinToString(", ") { "${it.label}=${states.getValue(it)}" }
            .ifEmpty { "none" }

    private const val BUDGET_EXHAUSTED = "budget_exhausted"
}
