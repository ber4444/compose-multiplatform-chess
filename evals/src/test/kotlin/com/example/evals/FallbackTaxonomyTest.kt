package com.example.evals

import com.example.ondeviceai.AiRoutePolicyDecider.FallbackReason
import kotlin.test.Test
import kotlin.test.assertEquals

class FallbackTaxonomyTest {

    @Test
    fun `maps AiRoutePolicyDecider fallback reasons to product UI states`() {
        assertEquals(FallbackUiState.LABELED, FallbackTaxonomy.classifyReason(FallbackReason.Quota.description))
        assertEquals(FallbackUiState.RETRYABLE, FallbackTaxonomy.classifyReason(FallbackReason.Timeout.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.NoLocalModel.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.Background.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.Thermal.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.Validation.description))
        assertEquals(
            FallbackUiState.SILENT,
            FallbackTaxonomy.classifyReason("generation error: [ErrorCode 30] Background usage is blocked."),
        )
        assertEquals(FallbackUiState.BUDGET_EXHAUSTED, FallbackTaxonomy.classifyReason("budget_exhausted"))
    }
}
