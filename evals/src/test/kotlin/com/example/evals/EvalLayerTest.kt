package com.example.evals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EvalLayerTest {

    @Test
    fun `defines exactly four distinct evaluation layers in order`() {
        assertEquals(
            listOf("L1", "L2", "L3", "L4"),
            EvalLayer.entries.map { it.code },
        )
    }

    @Test
    fun `overview table documents every layer and its suites`() {
        val table = EvalLayer.renderOverviewTable()
        EvalLayer.entries.forEach { layer ->
            assertTrue(layer.title in table, "missing title for ${layer.code}")
            assertTrue(layer.suitesAndCommands in table, "missing commands for ${layer.code}")
        }
    }
}
