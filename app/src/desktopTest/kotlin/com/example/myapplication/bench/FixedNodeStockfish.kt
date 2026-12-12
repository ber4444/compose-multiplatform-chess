package com.example.myapplication.bench

import com.example.myapplication.BestMoveResult
import com.example.myapplication.ChessEngine
import com.example.myapplication.UciEvaluation
import com.example.myapplication.resolveStockfishPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A Stockfish whose answers depend only on the position: each search is `go nodes [nodes]` on one
 * thread, from a cleared hash table. Test-only, for [GoldenFactsExport].
 *
 * **Why the export needs its own engine.** The app's `DesktopStockfishEngine` searches by
 * `go movetime`, and how far a search gets in a fixed time depends on how busy the machine is.
 * The 2026-11 and 2026-12 facts files were exported with the same Stockfish 19 and the same scoring
 * code, yet 27 of 100 move classes and 30 better moves differ between them. A regenerated file
 * should differ from the last one only where the code changed, so this engine removes each source of
 * run-to-run variance:
 *
 *  - **A node budget instead of a time budget.** The search stops at the same node every run, at
 *    any CPU speed or load.
 *  - **`Threads 1`.** Helper threads share the hash table and race on it, so a multi-threaded search
 *    doesn't repeat even at a fixed node count.
 *  - **A fixed `Hash`, cleared by `ucinewgame` before every search.** Otherwise each search starts
 *    from what the previous ones left in the table, and a case's facts would depend on which cases
 *    ran before it.
 *  - **`Skill Level 20`.** Below 20, Stockfish picks among its top moves with a time-seeded random
 *    generator. 20 is the default; it is set so that the reason is written down.
 *
 * Scores are parsed and turned to White's perspective with the same [UciEvaluation] calls
 * `BaseStockfishEngine` uses: the last `info … score` before `bestmove`. The `thinkTimeMs`
 * arguments are ignored.
 *
 * The result is reproducible for one Stockfish build and network. A different Stockfish version
 * searches differently at the same node count, so `evals/golden/README.md` records the version.
 *
 * `DesktopStockfishEngine` and `BaseStockfishEngine` are not changed for this. They are the app's
 * engine bridge, and a time budget is what the app and the on-device bench runners should search
 * with.
 */
class FixedNodeStockfish(
    val nodes: Long,
    val hashMb: Int = DEFAULT_HASH_MB,
    private val executable: String = resolveStockfishPath(),
    /** Per search. Generous, because a busy machine slows a node budget down without changing it. */
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : ChessEngine {

    init {
        require(nodes > 0) { "node budget must be positive: $nodes" }
    }

    /** The engine's `id name` line, e.g. "Stockfish 19". Null until [start] succeeds. */
    var engineId: String? = null
        private set

    private var process: Process? = null
    private var writer: OutputStreamWriter? = null
    private val lines = LinkedBlockingQueue<String>()
    private val mutex = Mutex()

    /** Launches Stockfish and applies the fixed options. False when there is no Stockfish to run. */
    fun start(): Boolean {
        check(process == null) { "already started" }
        val started = try {
            ProcessBuilder(executable).redirectErrorStream(true).start()
        } catch (_: IOException) {
            return false
        }
        process = started
        writer = OutputStreamWriter(started.outputStream)
        val reader = BufferedReader(InputStreamReader(started.inputStream))
        Thread({
            try {
                while (true) lines.put(reader.readLine() ?: break)
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            }
        }, "FixedNodeStockfishReader").apply {
            isDaemon = true
            start()
        }

        return try {
            send("uci")
            engineId = awaitLine(STARTUP_TIMEOUT_MS) { it == "uciok" }
                .firstOrNull { it.startsWith("id name ") }
                ?.removePrefix("id name ")
            send("setoption name Threads value 1")
            send("setoption name Hash value $hashMb")
            send("setoption name Skill Level value 20")
            send("isready")
            awaitLine(STARTUP_TIMEOUT_MS) { it == "readyok" }
            true
        } catch (_: IllegalStateException) {
            close()
            false
        }
    }

    override suspend fun getBestMove(fen: String, thinkTimeMs: Long?): BestMoveResult? =
        search(fen).let { BestMoveResult(it.uci, it.whiteCp) }

    override suspend fun evaluate(fen: String, thinkTimeMs: Long?): Int? = search(fen).whiteCp

    private class Search(val uci: String, val whiteCp: Int?)

    private suspend fun search(fen: String): Search = mutex.withLock {
        withContext(Dispatchers.IO) {
            check(process != null) { "not started" }
            send("ucinewgame")
            send("isready")
            awaitLine(timeoutMs) { it == "readyok" }
            send("position fen $fen")
            send("go nodes $nodes")
            val output = awaitLine(timeoutMs) { it.startsWith("bestmove") }
            val uci = output.last().split(" ").getOrNull(1)
                ?: error("no move in '${output.last()}' for $fen")
            val cp = output.mapNotNull(UciEvaluation::parseInfoScore).lastOrNull()
            Search(uci, cp?.let { UciEvaluation.toWhitePerspective(it, UciEvaluation.isWhiteToMove(fen)) })
        }
    }

    override fun close() {
        try {
            send("quit")
        } catch (_: IOException) {
        }
        process?.let { if (!it.waitFor(2, TimeUnit.SECONDS)) it.destroy() }
        process = null
        writer = null
    }

    private fun send(command: String) {
        val out = writer ?: throw IOException("not started")
        out.write("$command\n")
        out.flush()
    }

    /**
     * Lines up to and including the first that matches [done]. A timeout ends the engine rather than
     * returning: its reply to this command would otherwise be read as the reply to the next one.
     */
    private fun awaitLine(timeoutMs: Long, done: (String) -> Boolean): List<String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        val seen = mutableListOf<String>()
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            val line = if (remaining > 0) lines.poll(remaining, TimeUnit.MILLISECONDS) else null
            if (line == null) {
                process?.destroy()
                process = null
                error("Stockfish did not answer within $timeoutMs ms; last lines: ${seen.takeLast(3)}")
            }
            seen += line
            if (done(line)) return seen
        }
    }

    companion object {
        /** Stockfish's own default, which is also what the app's engine searches with. */
        const val DEFAULT_HASH_MB = 16
        const val DEFAULT_TIMEOUT_MS = 10 * 60_000L
        private const val STARTUP_TIMEOUT_MS = 10_000L
    }
}
