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
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.NoNetwork.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.NoRoute.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.Background.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.Thermal.description))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(FallbackReason.Validation.description))
        assertEquals(
            FallbackUiState.SILENT,
            FallbackTaxonomy.classifyReason("generation error: [ErrorCode 30] Background usage is blocked."),
        )
        assertEquals(FallbackUiState.BUDGET_EXHAUSTED, FallbackTaxonomy.classifyReason("budget_exhausted"))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason(null))
    }

    @Test
    fun `free-text reasons stay silent whatever words they contain, as in the app`() {
        // FallbackPresentation.of maps every FallbackReason.Other to Silent. The first version of
        // this taxonomy matched keywords and would have reported these as Retryable and Labeled.
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason("generation error: socket timeout"))
        assertEquals(FallbackUiState.SILENT, FallbackTaxonomy.classifyReason("generation error: quota exceeded"))
        assertEquals(
            FallbackReason.Other("cloud route not supported"),
            FallbackTaxonomy.reasonOf("cloud route not supported"),
        )
        assertEquals(FallbackReason.Timeout, FallbackTaxonomy.reasonOf(" ${FallbackReason.Timeout.description} "))
    }

    @Test
    fun `renders counts in a fixed order`() {
        assertEquals(
            "silent=2, retryable=1",
            FallbackTaxonomy.render(mapOf(FallbackUiState.RETRYABLE to 1, FallbackUiState.SILENT to 2)),
        )
        assertEquals("none", FallbackTaxonomy.render(emptyMap()))
    }
}
