package com.example.evals

import kotlin.test.Test
import kotlin.test.assertEquals

class ChatStreamTimingTest {

    private fun ms(vararg arrivalsMs: Long) = ChatStreamTiming.of(arrivalsMs.map { it * 1_000_000L })

    @Test
    fun `gaps are measured between consecutive tokens`() {
        assertEquals(listOf(10_000L, 30_000L), ms(0, 10, 40).gapsUs)
        assertEquals(emptyList(), ms(5).gapsUs)
        assertEquals(emptyList(), ms().gapsUs)
    }

    @Test
    fun `a pause of at least the burst gap starts a new burst`() {
        assertEquals(1, ms(0, 10, 20).bursts)
        assertEquals(2, ms(0, 10, 110, 120).bursts)
        assertEquals(3, ms(0, 500, 1000).bursts)
        assertEquals(1, ms(7).bursts)
        assertEquals(0, ms().bursts)
    }

    @Test
    fun `summary reports nearest-rank gap percentiles and bursts per turn`() {
        val lines = ChatStreamTiming.summaryLines(listOf(ms(0, 10, 20), ms(0, 10, 210)))
        // Gaps 10, 10, 10, 200 ms: p50 is the 2nd, p95 the 4th.
        assertEquals("inter_token_gap_ms p50=10.0 p95=200.0 max=200.0", lines[0])
        assertEquals("bursts_per_turn p50=1 max=2 (gap >= 100 ms starts a burst)", lines[1])
    }

    @Test
    fun `a route that never streamed two tokens says so`() {
        assertEquals(1, ChatStreamTiming.summaryLines(listOf(ms(3))).size)
    }
}
