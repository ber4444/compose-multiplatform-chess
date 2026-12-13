package com.example.evals

/**
 * The four-layer evaluation architecture for the chess app.
 *
 * Generic LLM leaderboards (`TinyMMLU`, `AA-Omniscience`, closed-book `ChessQA`) and generic
 * mobile hardware suites (`MLPerf Mobile`) are deliberately excluded: text AI surfaces here are
 * grounded in Stockfish assessments or BM25 retrieval rather than parametric recall, and real
 * device behavior is governed by our LiteRT Maia runtime, Filament 3D rendering, and vendor text
 * APIs. General instruction/tool-calling checks (`IFBench`, `BFCL`) are reserved for one-off
 * pre-integration model screening before wiring a new runtime.
 */
enum class EvalLayer(
    val code: String,
    val title: String,
    val scope: String,
    val suitesAndCommands: String,
    val ciGate: String,
) {
    ENGINE_AND_ML(
        code = "L1",
        title = "Engine & Non-LLM ML",
        scope = "Legal moves, Stockfish MoveAssessor/MotifDetector, Maia-3 parity with PyTorch per rating band",
        suitesAndCommands = "`:chess-core:check`, `*Perft*`, `PerftDeepTest`, `MaiaEncoderTest`, `MaiaOnDeviceTest`",
        ciGate = "Required (`android-tests.yml` + nightly deep perft)",
    ),
    ROUTING_RETRIEVAL_GROUNDING(
        code = "L2",
        title = "Routing, Retrieval & Grounding",
        scope = "AiRoutePolicyDecider invariants, BM25/book retrieval, prompt/validator grounding, diagnostics",
        suitesAndCommands = "`:evals:test`, `:evals:run`, `:server:test`, `:ondeviceai:check`, `:evals:scoreDeviceRun`",
        ciGate = "Required (`ai-coach-evals.yml` + `:evals:run`)",
    ),
    ON_DEVICE_PERFORMANCE(
        code = "L3",
        title = "On-Device & System Perf",
        scope = "Startup/idle 3D power (Perfetto), TTFT/complete & end-to-end latency, native heap, thermal/ErrorCode 30, server RSS & SpendLedger",
        suitesAndCommands = "`:macrobenchmark:connectedBenchmarkReleaseAndroidTest`, `bench/run_android.sh`, `iosAppUITests`, `:server:test`",
        ciGate = "Manual device benches + `:server:test` spend/usage gates",
    ),
    PRODUCT_QUALITY(
        code = "L4",
        title = "Product & Coaching Quality",
        scope = "Readability/tone (`FluencyScorer`), Claude-audited semantic hallucination, blind preference vs. deterministic baseline, user-perceived latency & typed fallbacks",
        suitesAndCommands = "`:evals:run` (`FluencyScorer`), `:evals:scoreDeviceRun`, `EVAL_CALIBRATION=1`, `:evals:exportAuditPack` / `:evals:scoreAudit` (Claude review)",
        ciGate = "Scored in `:evals:run`; Claude's blind audit gates attaching any LLM",
    );

    companion object {
        fun renderOverviewTable(): String = buildString {
            appendLine("## Evaluation layers")
            appendLine()
            appendLine("| Layer | Scope | Suites & Commands | CI Gate |")
            appendLine("|---|---|---|---|")
            entries.forEach { layer ->
                appendLine("| **${layer.code}: ${layer.title}** | ${layer.scope} | ${layer.suitesAndCommands} | ${layer.ciGate} |")
            }
        }.trimEnd()
    }
}
