package com.example.literteval

import com.example.ondeviceai.AiAvailability
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.AiRoutePolicyDecider
import com.example.ondeviceai.AiUserSetting
import com.example.ondeviceai.DefaultAiCoachOrchestrator
import com.example.ondeviceai.MoveCoachEvent
import com.example.ondeviceai.MoveCoachResult
import com.example.ondeviceai.MoveCoachRequest
import com.example.ondeviceai.VendorRoute
import com.example.ondeviceai.VendorRouteExecutor
import com.example.ondeviceai.bench.BenchProbe
import com.example.ondeviceai.litertlm.LitertLmModelStore
import com.example.ondeviceai.litertlm.LitertLmTextGenerator
import com.example.ondeviceai.probeAvailableLocalVendors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.system.exitProcess

/**
 * The desktop Move Coach bench: the shipped LiteRT-LM generator, driven through the shipped
 * [DefaultAiCoachOrchestrator], over the golden set's pre-assessed facts.
 *
 * ```
 * ./gradlew :litert-eval:run --args="<facts.json> <results.jsonl> [modelUrl] [limit]"
 * ./gradlew :evals:scoreDeviceRun -Pfile=<results.jsonl>
 * ```
 *
 * **Why the facts come from a file.** The Android and iOS bench runners compare models by replaying
 * one pre-assessed facts file (`GoldenFixtures` detects the shape), so no model sees a fact another
 * did not. This driver reads the same shape, so a desktop row and a phone row for one case were
 * built from the same prompt. It cannot call `GoldenFixtures` itself: that lives in `:app`, and
 * this module exists to keep its own dependency graph (see `build.gradle.kts`).
 *
 * **Why the orchestrator and not the generator.** The previous version of this driver called
 * `LitertLmTextGenerator.generate` directly with a request it built itself, every case graded BEST
 * with no facts, and scored the result with an external script. That measured a prompt the app
 * never sends. Here the request is the app's, and the path is the app's: decide → execute → status
 * → generate → strip → validate, with the orchestrator's own timeout. What the bench adds is a
 * [BenchProbe], the same hook the phone runners use.
 *
 * **Output** is one JSONL row per case with the columns `GoldenFixtures.jsonLine` writes, so
 * `:evals:scoreDeviceRun` scores it with no desktop-specific code and cross-checks every verdict
 * against the validator result recorded here.
 *
 * Run from anywhere; the `run` task's working directory is this module, so pass absolute paths.
 */
fun main(args: Array<String>) {
    val factsPath = args.getOrNull(0) ?: usage()
    val outPath = args.getOrNull(1) ?: usage()
    args.getOrNull(2)?.takeIf { it.isNotBlank() && it != "-" }?.let {
        // Read once by LitertLmModelStore's initializer, so it must be set before first use.
        System.setProperty("chess.coach.modelUrl", it)
    }
    val limit = args.getOrNull(3)?.toIntOrNull()

    val fixtures = loadFacts(File(factsPath)).let { if (limit != null) it.take(limit) else it }
    val out = File(outPath).apply { parentFile?.mkdirs(); writeText("") }
    println("desktop Move Coach bench: ${fixtures.size} cases, model ${LitertLmModelStore.modelFilename}")

    if (!LitertLmModelStore.isDownloaded()) {
        println("Downloading ${LitertLmModelStore.modelUrl} …")
        val downloadStart = System.currentTimeMillis()
        LitertLmModelStore.download { frac -> if (frac >= 0) print("\r  ${(frac * 100).toInt()}%") }
        println("\n  downloaded in ${System.currentTimeMillis() - downloadStart} ms")
    }

    val executor = VendorRouteExecutor()
    val contextProvider: suspend () -> AiContextSnapshot = {
        // Identical to desktop Main.kt's attachMoveCoach.
        AiContextSnapshot(
            availableLocalVendors = probeAvailableLocalVendors(),
            isAppForegrounded = true,
            userSetting = AiUserSetting.OFFLINE_ONLY,
        )
    }

    runBlocking {
        // Cold load, timed on its own: Engine construction + initialize() from the cached file.
        // The orchestrator never sees it, because production awaits warmup before attaching.
        val generator = executor.execute(VendorRoute.LiteRtLm()) as LitertLmTextGenerator
        val initStart = System.currentTimeMillis()
        generator.awaitWarmup()
        val initEnd = System.currentTimeMillis()
        val status = generator.status()
        if (status !is AiAvailability.Available) {
            System.err.println("LiteRT-LM did not become available: $status")
            exitProcess(1)
        }
        println("cold load ${initEnd - initStart} ms")

        val json = Json { encodeDefaults = true; explicitNulls = true }
        fixtures.forEachIndexed { index, fixture ->
            val row = runOne(fixture, executor, contextProvider, initStart, initEnd, isWarm = index > 0)
            out.appendText(json.encodeToString(BenchRow.serializer(), row) + "\n")
            val outcome = if (row.fallbackTriggered) "fallback (${row.fallbackReason})" else "accepted"
            println("  [${index + 1}/${fixtures.size}] ${fixture.id}: ${row.completeMs - row.generateStartMs} ms, $outcome")
        }
        generator.release()
    }
    println("wrote ${fixtures.size} rows to $outPath")
    // litertlm-jvm's native engine keeps non-daemon threads alive; exit explicitly.
    exitProcess(0)
}

private fun usage(): Nothing {
    System.err.println("usage: :litert-eval:run --args=\"<facts.json> <results.jsonl> [modelUrl|-] [limit]\"")
    exitProcess(2)
}

private suspend fun runOne(
    fixture: FactsCase,
    executor: VendorRouteExecutor,
    contextProvider: suspend () -> AiContextSnapshot,
    initStart: Long,
    initEnd: Long,
    isWarm: Boolean,
): BenchRow {
    var genStart = 0L
    var firstToken = 0L
    var complete = 0L
    var tokens = 0
    var fallback = false
    var fallbackReason: String? = null
    var rawOutput: String? = null
    val probe = object : BenchProbe {
        override fun onInitStart() = Unit
        override fun onInitEnd() = Unit
        override fun onGenerateStart() { genStart = System.currentTimeMillis() }
        override fun onFirstToken() { firstToken = System.currentTimeMillis() }
        override fun onGenerateComplete(tokenCount: Int) { complete = System.currentTimeMillis(); tokens = tokenCount }
        // The description, as the phone runners record it, so the same scorer reads all three.
        override fun onFallback(reason: AiRoutePolicyDecider.FallbackReason) {
            fallback = true
            fallbackReason = reason.description
        }
        override fun onRawOutput(text: String) { rawOutput = text }
    }
    val request = fixture.toRequest()
    var engineFirstTokenMs: Long? = null
    DefaultAiCoachOrchestrator(executor = executor, contextProvider = contextProvider, benchProbe = probe)
        .explainMoveStreaming(request)
        .collect { event ->
            val result = (event as? MoveCoachEvent.Complete)?.result
            if (result is MoveCoachResult.Success) engineFirstTokenMs = result.explanation.metrics.firstTokenMs
        }
    if (complete == 0L) complete = System.currentTimeMillis()

    return BenchRow(
        caseId = fixture.id,
        isFallbackGolden = false,
        factsPopulated = true,
        tags = fixture.tags,
        moveDisplay = request.moveDisplay,
        deterministicExplanation = request.deterministicExplanation,
        moveClassName = request.moveClassName,
        motifs = request.motifs,
        winPercentLost = request.winPercentLost,
        betterMoveDisplay = request.betterMoveDisplay,
        deviceModel = hostDescription(),
        osVersion = "${System.getProperty("os.name")} ${System.getProperty("os.version")}",
        appVersion = "litert-eval",
        modelIdentifier = "litertlm-" + LitertLmModelStore.modelFilename.removeSuffix(".litertlm"),
        isWarm = isWarm,
        timestampMs = System.currentTimeMillis(),
        initStartMs = initStart,
        initEndMs = initEnd,
        generateStartMs = genStart,
        firstTokenMs = firstToken,
        completeMs = complete,
        tokenCount = tokens,
        peakMemoryBytes = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() },
        thermalStatusBefore = 0,
        thermalStatusAfter = 0,
        fallbackTriggered = fallback,
        isEmulator = false,
        fallbackReason = fallbackReason,
        rawOutput = rawOutput,
        engineFirstTokenMs = engineFirstTokenMs,
    )
}

private fun hostDescription(): String =
    runCatching {
        ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string").start()
            .inputStream.bufferedReader().readText().trim()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: System.getProperty("os.arch")

/** The pre-assessed shape `GoldenFixtures.preAssessedJson` writes and `GoldenFixtures.load` replays. */
@Serializable
private data class FactsCase(
    val id: String,
    val moveUci: String,
    val moveDisplay: String,
    val deterministicHeadline: String,
    val deterministicExplanation: String,
    val tags: List<String> = emptyList(),
    val moveClassName: String? = null,
    val motifs: List<String> = emptyList(),
    val winPercentLost: Double? = null,
    val betterMoveDisplay: String? = null,
) {
    /** Field for field what `GoldenFixtures.preAssessed` builds, so the prompts match the phones'. */
    fun toRequest() = MoveCoachRequest(
        moveUci = moveUci,
        moveDisplay = moveDisplay,
        deterministicHeadline = deterministicHeadline,
        deterministicExplanation = deterministicExplanation,
        engineDifficultyName = "Hard",
        moveClassName = moveClassName,
        motifs = motifs,
        winPercentLost = winPercentLost,
        betterMoveDisplay = betterMoveDisplay,
    )
}

private fun loadFacts(file: File): List<FactsCase> =
    Json.decodeFromString(ListSerializer(FactsCase.serializer()), file.readText())

/** The columns of `GoldenFixtures.jsonLine`, which `:evals:scoreDeviceRun` reads. */
@Serializable
private data class BenchRow(
    val caseId: String,
    val isFallbackGolden: Boolean,
    val factsPopulated: Boolean,
    val tags: List<String>,
    val moveDisplay: String,
    val deterministicExplanation: String,
    val moveClassName: String?,
    val motifs: List<String>,
    val winPercentLost: Double?,
    val betterMoveDisplay: String?,
    val deviceModel: String,
    val osVersion: String,
    val appVersion: String,
    val modelIdentifier: String,
    val isWarm: Boolean,
    val timestampMs: Long,
    val initStartMs: Long,
    val initEndMs: Long,
    val generateStartMs: Long,
    val firstTokenMs: Long,
    val completeMs: Long,
    val tokenCount: Int,
    val peakMemoryBytes: Long,
    val thermalStatusBefore: Int,
    val thermalStatusAfter: Int,
    val fallbackTriggered: Boolean,
    val isEmulator: Boolean,
    val fallbackReason: String?,
    val rawOutput: String?,
    /**
     * Desktop-only, and the only honest first-token figure here: the generator buffers the whole
     * generation to strip `<think>` before emitting, so the probe's `firstTokenMs` is the complete
     * time. This is when the engine produced its first raw text, deliberation included.
     */
    val engineFirstTokenMs: Long? = null,
)
