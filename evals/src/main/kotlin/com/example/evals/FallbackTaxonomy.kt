package com.example.evals

import com.example.ondeviceai.AiRoutePolicyDecider.FallbackReason

/**
 * Product-level fallback presentation states matching `:app`'s `FallbackPresentation`, plus the
 * server's `budget_exhausted` terminal state.
 *
 * A bare fallback count conflates silent deterministic substitutions (no-model, validation veto,
 * backgrounded, thermal) with user-visible quota/timeout disruptions. Reporting this breakdown
 * preserves that distinction across device and server runs.
 */
enum class FallbackUiState(val label: String) {
    SILENT("silent"),
    LABELED("labeled"),
    RETRYABLE("retryable"),
    BUDGET_EXHAUSTED("budget_exhausted"),
}

object FallbackTaxonomy {
    fun classifyReason(reason: String?): FallbackUiState {
        val lower = reason?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return FallbackUiState.SILENT
        return when {
            lower == "budget_exhausted" || "daily spend cap" in lower -> FallbackUiState.BUDGET_EXHAUSTED
            lower == FallbackReason.Quota.description || "quota" in lower || "busy" in lower -> FallbackUiState.LABELED
            lower == FallbackReason.Timeout.description || "timeout" in lower || "timed out" in lower -> FallbackUiState.RETRYABLE
            else -> FallbackUiState.SILENT
        }
    }

    fun countStates(reasons: Iterable<String?>): Map<FallbackUiState, Int> =
        reasons.groupingBy(::classifyReason).eachCount()
}
