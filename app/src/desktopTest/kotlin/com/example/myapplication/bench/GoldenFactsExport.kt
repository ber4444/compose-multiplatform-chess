package com.example.myapplication.bench

import com.example.myapplication.DesktopStockfishEngine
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
 * A no-op unless the variable is set: it needs a system Stockfish and ~3 minutes of searching
 * (two 1 s searches per case at [EngineDifficulty.HARD], the same budget the device runners use),
 * neither of which CI should pay for on every build.
 *
 * Uses the shared [GoldenFixtures.load] and therefore `assessGoldenCase`, the code path the Android
 * and iOS bench runners assess with, rather than a second assessment written for the export.
 */
class GoldenFactsExport {

    @Test
    fun exportGoldenFacts() {
        val out = System.getenv("CHESS_EXPORT_GOLDEN_FACTS")?.takeIf { it.isNotBlank() } ?: return
        // desktopTest runs with the :app module as its working directory.
        val golden = File("../evals/golden/candidates.json")
        assertTrue(golden.isFile, "golden set not found at ${golden.absolutePath}")

        val engine = DesktopStockfishEngine()
        if (!engine.start()) fail("no system Stockfish; install one (brew install stockfish)")
        try {
            val loaded = runBlocking {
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
}
