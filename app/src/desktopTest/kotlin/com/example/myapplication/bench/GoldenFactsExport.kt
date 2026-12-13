package com.example.myapplication.bench

import com.example.myapplication.EngineDifficulty
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Assesses the golden set once with this host's Stockfish and writes the facts in the pre-assessed
 * shape that `GoldenFixtures.load` replays, so every on-device model can be compared on identical
 * prompts without its own engine in the loop.
 *
 * ```
 * CHESS_EXPORT_GOLDEN_FACTS=$PWD/evals/golden/move-coach-facts-<yyyy-mm>.json \
 *   ./gradlew :app:desktopTest --tests "*GoldenFactsExport*"
 * ```
 *
 * A no-op unless the variable is set: it needs a system Stockfish and a few minutes of searching,
 * neither of which CI should pay for on every build.
 *
 * **The export is deterministic.** Every search is [NODES] nodes on one thread from a cleared hash
 * table ([FixedNodeStockfish]), so the same code and the same Stockfish write the same bytes, and a
 * regenerated file differs from the last one only where the code changed. It used to search with
 * the app's engine at [EngineDifficulty.HARD]'s 1 s `movetime`, which doesn't repeat: two exports
 * with identical code disagreed on 27 of 100 move classes. `CHESS_EXPORT_GOLDEN_NODES` overrides the
 * budget, for recalibrating it; a file exported at another budget is not comparable with the others.
 *
 * Uses the shared [GoldenFixtures.load] and therefore `assessGoldenCase`, the code path the Android
 * and iOS bench runners assess with, rather than a second assessment written for the export. Only
 * the engine differs: the runners search with their platform's engine and a time budget.
 */
class GoldenFactsExport {

    @Test
    fun exportGoldenFacts() {
        val out = System.getenv("CHESS_EXPORT_GOLDEN_FACTS")?.takeIf { it.isNotBlank() } ?: return
        val nodes = System.getenv("CHESS_EXPORT_GOLDEN_NODES")?.takeIf { it.isNotBlank() }?.toLong() ?: NODES
        // desktopTest runs with the :app module as its working directory.
        val golden = File("../evals/golden/candidates.json")
        assertTrue(golden.isFile, "golden set not found at ${golden.absolutePath}")

        val engine = FixedNodeStockfish(nodes)
        if (!engine.start()) fail("no system Stockfish; install one (brew install stockfish)")
        try {
            println("assessing with ${engine.engineId} at $nodes nodes per search, ${engine.hashMb} MB hash")
            val loaded = runBlocking {
                // The time budget is ignored: FixedNodeStockfish searches a node count.
                GoldenFixtures.load(golden.readText(), engine, EngineDifficulty.HARD.thinkTimeMs)
            }
            assertTrue(!loaded.isFallback, "golden set did not parse")
            assertTrue(loaded.unassessed.isEmpty(), "unassessed cases: ${loaded.unassessed}")
            File(out).writeText(GoldenFixtures.preAssessedJson(loaded.fixtures) + "\n")
            println("wrote ${loaded.fixtures.size} assessed golden cases to $out")
        } finally {
            engine.close()
        }
    }

    companion object {
        /**
         * Nodes per search. Chosen to match the old 1 s HARD `movetime` on an idle M4 with one
         * thread; see `evals/golden/README.md` for the measurement. Changing it changes every file
         * exported afterwards, so it is a reason for a new dated facts file, like a code change.
         */
        const val NODES = 500_000L
    }
}
