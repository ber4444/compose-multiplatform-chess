package com.example.evals

import java.util.Locale

/**
 * How a chat answer arrived, not just when it started and ended.
 *
 * TTFT and completion time say nothing about the stream in between: an answer that trickles one
 * token every 40 ms and one that arrives as a single burst after a 2 s stall have the same two
 * numbers and read completely differently in the panel. This summarises the gaps between token
 * events of one turn, and how many bursts they form.
 */
internal data class ChatStreamTiming(
    val tokenEvents: Int,
    /** Gaps between consecutive token events, in microseconds; empty with fewer than two tokens. */
    val gapsUs: List<Long>,
) {
    /** Groups of tokens separated by a gap of at least [BURST_GAP_US]; 0 with no tokens. */
    val bursts: Int
        get() = if (tokenEvents == 0) 0 else 1 + gapsUs.count { it >= BURST_GAP_US }

    companion object {
        /** A pause the reader notices. Below it consecutive tokens render as one burst. */
        const val BURST_GAP_US = 100_000L

        /** [tokenArrivalNs] are `System.nanoTime()` readings, one per token event, in order. */
        fun of(tokenArrivalNs: List<Long>): ChatStreamTiming =
            ChatStreamTiming(
                tokenEvents = tokenArrivalNs.size,
                gapsUs = tokenArrivalNs.zipWithNext { a, b -> ((b - a) / 1_000L).coerceAtLeast(0L) },
            )

        /** One line per statistic for `build/<route>-timings.txt`, over every turn of a route. */
        fun summaryLines(turns: List<ChatStreamTiming>): List<String> {
            val gaps = turns.flatMap { it.gapsUs }.sorted()
            val bursts = turns.filter { it.tokenEvents > 0 }.map { it.bursts.toLong() }.sorted()
            if (gaps.isEmpty()) return listOf("inter_token_gap_ms n/a (no turn streamed more than one token)")
            fun ms(us: Long?) = us?.let { String.format(Locale.ROOT, "%.1f", it / 1000.0) } ?: "n/a"
            return listOf(
                "inter_token_gap_ms p50=${ms(nearestRankPercentile(gaps, 0.50))} " +
                    "p95=${ms(nearestRankPercentile(gaps, 0.95))} max=${ms(gaps.last())}",
                "bursts_per_turn p50=${nearestRankPercentile(bursts, 0.50)} " +
                    "max=${bursts.lastOrNull() ?: 0} (gap >= ${BURST_GAP_US / 1000} ms starts a burst)",
            )
        }
    }
}
