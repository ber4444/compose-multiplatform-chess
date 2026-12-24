package com.example.evals

import com.example.coachapi.ChatStreamEvent
import com.example.coachapi.OpeningExplainRequest
import com.example.coachapi.OpeningExplainResponse
import com.example.coachapi.Passage
import com.example.coachapi.PositionChatRequest
import com.example.coachserver.ChatServerDependencies
import com.example.coachserver.ComposeAttempt
import com.example.coachserver.InMemoryPassageRepository
import com.example.coachserver.IndexedPassage
import com.example.coachserver.SeedMain
import com.example.coachserver.LlmComposer
import com.example.coachserver.OpeningQueryBuilder
import com.example.coachserver.PassageRetriever
import com.example.coachserver.PositionChatQueryBuilder
import com.example.coachserver.PositionChatService
import com.example.coachserver.RequestRateLimiter
import com.example.coachserver.RetrievalResult
import com.example.coachserver.ServerDependencies
import com.example.coachserver.TemplateChatComposer
import com.example.coachserver.TemplateComposer
import com.example.coachserver.TextComposer
import com.example.coachserver.openingCoachModule
import com.example.coachserver.selectComposer
import com.example.ondeviceai.AiTokenOrFinal
import com.example.ondeviceai.FakeTextGenerator
import com.example.ondeviceai.MoveCoachPromptBuilder
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.readLine
import com.example.ondeviceai.AiContextSnapshot
import com.example.ondeviceai.AiRoutePolicies
import com.example.ondeviceai.AiRoutePolicyDecider
import com.example.ondeviceai.AiUserSetting
import com.example.ondeviceai.ThermalState
import com.example.ondeviceai.VendorRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.roundToInt

fun main() {
    val cases = GoldenCaseLoader.load(Path.of("golden/candidates.json"))
    val openingCases = cases.filter { it.eco != null }
    // Deterministic + local-HTTP routes run inside testApplication (they need the in-process
    // test server). testApplication wraps its body in runTestWithRealTime, which has a HARD 60s
    // ceiling that can't be extended — neither passing a CoroutineContext nor an inner withTimeout
    // overrides it (Ktor's testApplication calls runTestWithRealTime$default with the timeout arg
    // defaulted). These routes are all fast/deterministic, so the ceiling is fine for them.
    val deterministicStats = runTestApplicationRoutes(cases, openingCases)

    // The optional LLM-composed route makes real blocking HTTP calls to an external provider
    // (~1-5s each across ~10 cases, easily > 60s total). It calls composer.compose() directly —
    // NOT the test server — so it doesn't need testApplication at all. Run it in a plain
    // runBlocking with no ceiling, then merge its stats into the scorecard.
    val llmStats = runBlocking { evaluateLlmComposed(openingCases) }

    // The deployed route is the same shape: real HTTP to a provider-backed server, paced under its
    // rate limit, so 100 cases take minutes. Inside testApplication it hit the 60s ceiling and
    // failed the whole run.
    val deployedStats = runBlocking { evaluateDeployed(openingCases) }

    val stats = deterministicStats + deployedStats + llmStats
    // Recalibration aid: `EVAL_CALIBRATION=1 ./gradlew :evals:run` prints the reading-grade
    // distribution the FluencySurface bounds are derived from. See
    // docs/benchmarks/on-device-ai/fluency-calibration.md.
    if (System.getenv("EVAL_CALIBRATION") == "1") {
        stats.forEach { System.err.println("[calibration] ${it.gradePercentiles()}") }
    }
    val scorecard = ScorecardWriter.render(
        cases.size,
        openingCases.size,
        stats,
        AuditHarness.readHistory(Path.of("audits/history.jsonl")),
    )
    Files.writeString(Path.of("scorecard.md"), scorecard)

    val regressions = stats.filter { it.available && it.collection == CollectionMode.AUTOMATED }
        .filter { it.groundingViolations > 0 || it.diagRetrievalViolations > 0 || it.diagTerminalViolations > 0 || it.diagCorpusViolations > 0 }
    check(regressions.isEmpty()) {
        "Grounding/diagnostic violations detected: ${regressions.joinToString { "${it.route}=${it.groundingViolations}/${it.diagRetrievalViolations}/${it.diagTerminalViolations}/${it.diagCorpusViolations}" }}"
    }

    val routingViolations = stats.firstOrNull { it.route == "route-selection" && it.available }?.fallbacks ?: 0
    check(routingViolations == 0) {
        "Layer 2 routing invariant violations detected: $routingViolations"
    }

    val templateChat = stats.firstOrNull { it.route == "local-template-chat" }
    if (templateChat != null && templateChat.available) {
        check(templateChat.diagnosticsCollected > 0) {
            "No row diagnostics collected for local-template-chat. Ensure ChatChunk.Diagnostics is emitted."
        }
    }
}

/**
 * Runs the deterministic + local-HTTP eval routes inside [testApplication]. These routes are all
 * fast (in-process fakes + a local test HTTP server) so they comfortably finish within
 * testApplication's hardcoded 60s ceiling. Returns their [RouteStats] for merging with the
 * optional LLM route (which runs outside testApplication — see [main]).
 */
private fun runTestApplicationRoutes(
    cases: List<GoldenCase>,
    openingCases: List<GoldenCase>,
): List<RouteStats> {
    // testApplication returns Unit, so thread the collected stats out via a captured holder.
    val collected = mutableListOf<RouteStats>()
    collected += evaluateRouteSelection()
    collected += evaluateBookRetrieval(openingCases)
    collected += evaluateBookRetrieval(
        GoldenCaseLoader.load(Path.of(OPENINGS_BY_FAMILY)),
        route = "book-retrieval-families",
    )
    testApplication {
        val dependencies = caseSpecificOpeningDependencies(openingCases)
        val chatDependencies = caseSpecificChatDependencies(openingCases)
        application {
            openingCoachModule(
                dependencies = dependencies,
                chatService = PositionChatService(chatDependencies),
                rateLimiter = RequestRateLimiter { true },
            )
        }
        val localClient = createClient { install(ContentNegotiation) { json() } }

        collected += evaluateFake(cases)
        collected += evaluateOpeningRoute("local-template", openingCases) { request ->
            localClient.post("/v1/openings/explain") {
                contentType(ContentType.Application.Json)
                setBody(request)
            }.body()
        }
        collected += evaluateChatRoute("local-template-chat", openingCases.toChatTranscripts(), localClient)
    }
    return collected
}



/**
 * Deterministic retrieval fake keyed by the production opening query. Each case gets only its own
 * passage, so a query-construction regression or mismatched retrieval produces a grounding failure
 * instead of being hidden by one passage containing every concept in the dataset.
 */
internal fun caseSpecificOpeningDependencies(
    cases: List<GoldenCase>,
    composer: TextComposer = TemplateComposer(),
): ServerDependencies {
    val requests = cases.map(GoldenCase::toOpeningRequest)
    val indexByQuery = requests.mapIndexed { index, request ->
        OpeningQueryBuilder.build(request) to index
    }.toMap()
    val passages = cases.map { case ->
        Passage(
            sourceId = "lichess-${case.eco?.lowercase() ?: "unknown"}-${case.id}",
            title = "${case.eco} opening concepts",
            // Prose, not bare tags. OpeningExplanationValidator grounds each output sentence by
            // requiring >=2 content-word overlaps with the cited passage's text; a passage whose
            // text is just "development, center." (the old shape) gives the model ~2 tokens of
            // chess vocabulary to reuse, so even a correct 2-3 sentence explanation fails the
            // per-sentence overlap check and the LLM route falls back 100% of the time — measuring
            // the template, not the composer. The backbone below covers the standard opening ideas
            // (development, central control, king safety) in real sentences, so any fluent
            // grounded explanation can satisfy the validator. The case-specific concept line is
            // prepended so retrieval still distinguishes cases by their expectedConcepts.
            text = openingConceptsPassage(case.expectedConcepts),
        )
    }
    return ServerDependencies(
        passageRepository = object : PassageRetriever {
            override fun retrieve(
                query: String,
                limit: Int,
                movesSan: List<String>,
                eco: String?,
            ): RetrievalResult {
                val index = indexByQuery[query] ?: -1
                return RetrievalResult(
                    passages.getOrNull(index)?.let(::listOf).orEmpty().take(limit),
                    eco,
                )
            }
        },
        composer = composer,
        corpusStatusReader = com.example.coachserver.CorpusStatusReader { com.example.coachapi.CorpusDiagnostics(ready = true) },
    )
}

/**
 * Deterministic chat-route dependencies. Same per-case retrieval isolation as the opening fake, but
 * keyed by the chat query builder (position + question) and feeding the deterministic
 * [TemplateChatComposer] — so the chat route is scored offline without any provider.
 */
internal fun caseSpecificChatDependencies(cases: List<GoldenCase>): ChatServerDependencies {
    val transcripts = cases.toChatTranscripts()
    // Index every (transcript, turn) request by the chat query the server will build for it, so each
    // turn of each case retrieves only its own passage — a retrieval regression surfaces as a
    // grounding failure rather than being masked by a catch-all passage.
    val indexByQuery = mutableMapOf<String, Int>()
    val passages = mutableListOf<Passage>()
    transcripts.forEach { transcript ->
        transcript.turns.forEachIndexed { turnIndex, turn ->
            val request = transcript.toRequest(turnIndex)
            indexByQuery[PositionChatQueryBuilder.build(request)] = passages.size
            passages.add(
                Passage(
                    sourceId = "lichess-${transcript.case.eco?.lowercase() ?: "unknown"}-${transcript.case.id}",
                    title = "${transcript.case.eco ?: "opening"} concepts",
                    text = openingConceptsPassage(turn.expectedConcepts),
                ),
            )
        }
    }
    return ChatServerDependencies(
        passageRepository = object : PassageRetriever {
            override fun retrieve(
                query: String,
                limit: Int,
                movesSan: List<String>,
                eco: String?,
            ): RetrievalResult {
                val index = indexByQuery[query] ?: -1
                return RetrievalResult(
                    passages.getOrNull(index)?.let(::listOf).orEmpty().take(limit),
                    eco,
                )
            }
        },
        streamingChatComposer = TemplateChatComposer(),
        corpusStatusReader = com.example.coachserver.CorpusStatusReader { com.example.coachapi.CorpusDiagnostics(ready = true) },
    )
}

/**
 * Builds a prose opening-concepts passage for a case. The case-specific [expectedConcepts] line is
 * prepended (keeps retrieval case-distinguishing), then a common backbone explains the standard
 * opening ideas in real sentences. See [caseSpecificOpeningDependencies] for why the backbone
 * exists: OpeningExplanationValidator needs prose-level token overlap per output sentence, and bare
 * tags can never provide it.
 */
private fun openingConceptsPassage(expectedConcepts: List<String>): String {
    val focus = expectedConcepts.mapNotNull(::describeConcept).joinToString(", ").ifBlank { "developing pieces" }
    return buildString {
        append("This opening's key ideas are ")
        append(focus)
        append(". ")
        append("Both sides fight for central squares with their pawns and develop their minor pieces ")
        append("toward active squares. King safety matters: players castle early to shield the king ")
        append("and connect the rooks. Piece development, central control, and king safety are the ")
        append("main themes.")
    }
}

/** Maps a golden-case concept tag to the chess phrase used in the passage. Mirrors MoveCoachPromptBuilder. */
private fun describeConcept(concept: String): String? = when (concept.lowercase().trim()) {
    "development", "develops" -> "developing the minor pieces"
    "center", "center-control", "central control" -> "contesting the center"
    "king safety", "king-safety" -> "improving king safety"
    "pawn tension", "pawn-tension" -> "creating pawn tension"
    "opening" -> "solid opening play"
    else -> concept
}

/**
 * Opening identification, scored offline against the checked-in corpus — the **cloud** grounding
 * gate that CI can actually run.
 *
 * The gap this closes: the on-device surfaces had a hard grounding gate and the two cloud surfaces
 * had none, because the only row that exercises cloud composition needs a provider key. That is the
 * precise shape of the failure that shipped — embedding-only retrieval answered 8 of 8 real
 * openings with the wrong opening, and every wrong answer was fluent, cited and validator-approved,
 * so *nothing downstream could notice*. Composition quality was gated; the retrieval it composes
 * from was not.
 *
 * Every golden case carries the ECO its move sequence belongs to, so the check is exact rather than
 * statistical: resolve the ECO from the moves through the same longest-prefix rule production uses
 * (see [InMemoryPassageRepository], whose book tier is checked against the SQL reference), and a mismatch is a
 * grounding violation. This runs with no database, no Docker, no network and no key, which is what
 * makes it AUTOMATED — and being AUTOMATED is what makes it fail the build.
 */
internal fun evaluateBookRetrieval(
    openingCases: List<GoldenCase>,
    corpusDirectory: String = CORPUS_DIRECTORY,
    route: String = "book-retrieval",
    retriever: PassageRetriever = corpusRetriever(corpusDirectory),
): RouteStats {
    val stats = RouteStats(route = route, collection = CollectionMode.AUTOMATED)
    val failures = openingCases.mapNotNull { case ->
        val retrieval = retriever.retrieve(OpeningQueryBuilder.build(case.toOpeningRequest()), 4, case.movesSan, null)
        val resolved = retrieval.resolvedEco
        stats.cases++
        if (resolved == case.eco && retrieval.passages.firstOrNull()?.title?.startsWith("${case.eco} ") == true) {
            null
        } else {
            stats.groundingViolations++
            "${case.id}: resolved ${resolved ?: "nothing"}, expected ${case.eco}"
        }
    }
    stats.note = if (failures.isEmpty()) {
        "ECO resolved from moves for all ${stats.cases} cases, " +
            "${openingCases.mapNotNull { it.eco }.distinct().size} distinct ECO code(s)"
    } else {
        "first mismatch: ${failures.first()}"
    }
    return stats
}

/**
 * The production retriever over the checked-in corpus. Deliberately not guarded by a
 * directory-exists check that degrades to "unavailable": a gate that disappears when its input
 * moves is the thing the `book-retrieval` rows exist to prevent.
 */
internal fun corpusRetriever(corpusDirectory: String = CORPUS_DIRECTORY): PassageRetriever =
    InMemoryPassageRepository(
        SeedMain.loadCorpus(Path.of(corpusDirectory)).map { IndexedPassage(it.passage, it.eco, it.moves) },
    )

/**
 * 100 openings, 20 per ECO volume, each continued past the book. `candidates.json` is all A00, so
 * a retriever that always answered A00 would pass `book-retrieval`; it cannot pass this set.
 */
internal const val OPENINGS_BY_FAMILY = "golden/openings-by-family.json"

/** Relative to `:evals`'s working directory, which is the module directory. */
internal const val CORPUS_DIRECTORY = "../server/corpus"

private fun evaluateRouteSelection(): RouteStats {
    val result = RouterEvalSuite.evaluate()
    val stats = RouteStats(route = "route-selection", collection = CollectionMode.AUTOMATED)
    stats.cases = result.totalEvaluated
    stats.fallbacks = result.violations
    return stats
}

private suspend fun evaluateFake(cases: List<GoldenCase>): RouteStats {
    val stats = RouteStats(route = "fake-generator", collection = CollectionMode.AUTOMATED)
    cases.forEach { case ->
        val generator = FakeTextGenerator(
            response = "${case.bestMoveUci} develops a piece and controls the center.",
        )
        val request = case.toMoveCoachRequest()
        val text = tokenText(generator.generate(MoveCoachPromptBuilder.build(request)).toList())
        val score = EvalScorer.scoreMove(case, text)
        stats.record(score, retried = false, fellBack = !score.grounded)
        generator.release()
    }
    return stats
}

/**
 * @param score grounds one answer. The default anchors it to the harness's own fixture passage,
 * which is what the local server retrieves. The deployed route retrieves from the live corpus and
 * passes [EvalScorer.scoreOpeningAgainstReturnedPassages] instead.
 */
private suspend fun evaluateOpeningRoute(
    name: String,
    cases: List<GoldenCase>,
    layer: EvalLayer = EvalLayer.ROUTING_RETRIEVAL_GROUNDING,
    collection: CollectionMode = CollectionMode.AUTOMATED,
    score: (GoldenCase, OpeningExplainRequest, OpeningExplainResponse) -> OutputScore = { case, _, response ->
        EvalScorer.scoreOpening(case, response.text, passageText = openingConceptsPassage(case.expectedConcepts))
    },
    request: suspend (OpeningExplainRequest) -> OpeningExplainResponse,
): RouteStats {
    val stats = RouteStats(route = name, layer = layer, collection = collection)
    cases.forEach { case ->
        val openingRequest = case.toOpeningRequest()
        val response = request(openingRequest)
        val diagnosticScore = response.diagnostics?.let { EvalScorer.scoreDiagnostics(case.eco, it) }
        stats.record(
            score(case, openingRequest, response),
            retried = false,
            fellBack = response.fellBack(),
            diagnosticScore = diagnosticScore
        )
    }
    return stats
}

/**
 * A provider answer the server replaced. The server reports that as `template-v1` with a
 * non-`completed` finishReason, never as a composer id containing "fallback", so the id alone
 * scored every vetoed LLM answer on a deployment as a success.
 */
private fun OpeningExplainResponse.fellBack(): Boolean =
    composerId.contains("fallback") || (diagnostics?.finishReason ?: "completed") != "completed"

/**
 * Scores the multi-turn chat route. Each scripted transcript is streamed turn-by-turn against the
 * in-process server; per-turn output is accumulated and scored for grounding (expected concepts
 * present — the "no drift across turns" check) and length. Falls back / retries are tracked but the
 * deterministic template composer neither retries nor falls back, so a violation here is a real
 * regression in the chat grounding path.
 */
private data class StreamedChatTurn(
    val events: List<ChatStreamEvent>,
    val ttftMs: Long,
    val completeMs: Long,
    val tokenEvents: Int,
    val timing: ChatStreamTiming,
)

private suspend fun evaluateChatRoute(
    name: String,
    transcripts: List<ChatTranscript>,
    client: HttpClient,
): RouteStats {
    val stats = RouteStats(route = name, collection = CollectionMode.AUTOMATED)
    val ttftSamples = mutableListOf<Long>()
    val completeSamples = mutableListOf<Long>()
    val tokenCounts = mutableListOf<Int>()
    val streamTimings = mutableListOf<ChatStreamTiming>()
    transcripts.forEach { transcript ->
        transcript.turns.forEachIndexed { turnIndex, turn ->
            val streamed = streamChat(client, transcript.toRequest(turnIndex))
            val events = streamed.events
            val text = events.accumulateTurnText()
            val diagEvent = events.lastOrNull { it.type == ChatStreamEvent.TYPE_DIAGNOSTICS }
            val diagnosticScore = diagEvent?.diagnostics?.let { EvalScorer.scoreDiagnostics(transcript.case.eco, it) }
            ttftSamples += streamed.ttftMs
            completeSamples += streamed.completeMs
            tokenCounts += streamed.tokenEvents
            streamTimings += streamed.timing
            stats.record(
                EvalScorer.scoreChat(turn, text),
                retried = false,
                fellBack = events.fellBack(),
                diagnosticScore = diagnosticScore
            )
        }
    }
    writeChatTimingSummary(name, ttftSamples, completeSamples, tokenCounts, streamTimings)
    return stats
}

private fun writeChatTimingSummary(
    route: String,
    ttftSamples: List<Long>,
    completeSamples: List<Long>,
    tokenCounts: List<Int>,
    streamTimings: List<ChatStreamTiming>,
) {
    if (ttftSamples.isEmpty()) return
    val sortedTtft = ttftSamples.sorted()
    val sortedComplete = completeSamples.sorted()
    val sortedTokens = tokenCounts.sorted()
    val summary = buildString {
        appendLine("route=$route turns=${ttftSamples.size}")
        appendLine("ttft_ms p50=${nearestRankPercentile(sortedTtft, 0.50)} p95=${nearestRankPercentile(sortedTtft, 0.95)}")
        appendLine("complete_ms p50=${nearestRankPercentile(sortedComplete, 0.50)} p95=${nearestRankPercentile(sortedComplete, 0.95)}")
        // Nearest-rank like the two lines above; `sorted[size / 2]` picked the upper median, so the
        // three p50s in this file were computed two different ways.
        val tokenP50 = nearestRankPercentile(sortedTokens.map { it.toLong() }, 0.50)
        appendLine("token_events min=${sortedTokens.first()} p50=$tokenP50 max=${sortedTokens.last()}")
        ChatStreamTiming.summaryLines(streamTimings).forEach { appendLine(it) }
    }
    java.io.File("build/$route-timings.txt").apply { parentFile?.mkdirs() }.writeText(summary)
}

/** Streams one chat turn over the in-process server, collecting the SSE [ChatStreamEvent]s and timing. */
private suspend fun streamChat(client: HttpClient, request: PositionChatRequest): StreamedChatTurn {
    val events = mutableListOf<ChatStreamEvent>()
    val json = Json { ignoreUnknownKeys = true }
    val startNs = System.nanoTime()
    var firstTokenNs: Long? = null
    var tokenEvents = 0
    val tokenArrivalNs = mutableListOf<Long>()
    client.preparePost("/v1/positions/chat/stream") {
        contentType(ContentType.Application.Json)
        setBody(request)
    }.execute { response ->
        if (response.status.value !in 200..299) return@execute
        val channel = response.bodyAsChannel()
        while (!channel.isClosedForRead) {
            val line = channel.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty()) continue
            val event = runCatching { json.decodeFromString(ChatStreamEvent.serializer(), payload) }.getOrNull()
                ?: continue
            if (event.type == ChatStreamEvent.TYPE_TOKEN) {
                tokenEvents++
                val now = System.nanoTime()
                tokenArrivalNs += now
                if (firstTokenNs == null) firstTokenNs = now
            } else if (firstTokenNs == null && (event.type == ChatStreamEvent.TYPE_FALLBACK || event.type == ChatStreamEvent.TYPE_DONE)) {
                firstTokenNs = System.nanoTime()
            }
            events.add(event)
            if (event.type == ChatStreamEvent.TYPE_DONE ||
                event.type == ChatStreamEvent.TYPE_FALLBACK ||
                event.type == ChatStreamEvent.TYPE_ERROR
            ) break
        }
    }
    val endNs = System.nanoTime()
    val ttftMs = ((firstTokenNs ?: endNs) - startNs) / 1_000_000L
    val completeMs = (endNs - startNs) / 1_000_000L
    return StreamedChatTurn(
        events = events,
        ttftMs = ttftMs.coerceAtLeast(0L),
        completeMs = completeMs.coerceAtLeast(0L),
        tokenEvents = tokenEvents,
        timing = ChatStreamTiming.of(tokenArrivalNs),
    )
}

private suspend fun evaluateDeployed(cases: List<GoldenCase>): RouteStats {
    val baseUrl = System.getenv("COACH_DEPLOYED_URL")?.trim()?.trimEnd('/')
        ?: return RouteStats(
            route = "deployed-cloud",
            layer = EvalLayer.PRODUCT_QUALITY,
            collection = CollectionMode.OPTIONAL,
            available = false,
            note = "COACH_DEPLOYED_URL not set",
        )
    // A provider-backed deployment answers in ~2-7 s and the first request may wake a suspended
    // machine, so the old 3 s timeout turned the whole row into "unreachable" on the first slow
    // answer. The deployment also allows 30 requests/minute per IP (FixedWindowRateLimiter), so
    // the cases are paced below that instead of being sent back to back into 429s.
    val intervalMs = System.getenv("EVAL_DEPLOYED_INTERVAL_MS")?.toLongOrNull()?.takeIf { it >= 0 } ?: 2_100L
    val client = HttpClient(CIO) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = false }) }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            socketTimeoutMillis = 30_000
            connectTimeoutMillis = 10_000
        }
    }
    val composers = sortedMapOf<String, Int>()
    val finishReasons = sortedMapOf<String, Int>()
    val latenciesMs = mutableListOf<Long>()
    val attemptLog = StringBuilder()
    val grounding = ReturnedPassageTally()
    var lastStart = 0L
    return try {
        client.get("$baseUrl/health")
        evaluateOpeningRoute(
            name = "deployed-cloud",
            cases = cases,
            layer = EvalLayer.PRODUCT_QUALITY,
            collection = CollectionMode.OPTIONAL,
            // The live corpus decides what comes back, and the response says what that was. Score
            // against it: the fixture passage states concepts the live corpus does not.
            score = { case, request, response ->
                val scored = EvalScorer.scoreOpeningAgainstReturnedPassages(
                    case,
                    response.text,
                    response.passages,
                    movesSan = request.movesSan,
                )
                grounding.record(scored)
                attemptLog.appendLine(
                    "case=${case.id} moves=${request.movesSan.joinToString(" ")} " +
                        "composer=${response.composerId} finish=${response.diagnostics?.finishReason} " +
                        "latency_ms=${latenciesMs.lastOrNull()} grounded=${scored.score.grounded} " +
                        "required=${scored.requiredConcepts} unsupported=${scored.unsupportedConcepts} " +
                        "uncovered=${scored.uncoveredConcepts} anchored=${scored.anchored} " +
                        "cited_lines=${scored.citedBookLines.map { "${it.sourceId}:${it.relation}" }} " +
                        "passages=${response.passages.map { it.sourceId }}",
                )
                attemptLog.appendLine(response.text).appendLine()
                scored.score
            },
        ) { request ->
            val wait = intervalMs - (System.currentTimeMillis() - lastStart)
            if (lastStart != 0L && wait > 0) delay(wait)
            lastStart = System.currentTimeMillis()
            val response: OpeningExplainResponse = client.post("$baseUrl/v1/openings/explain") {
                contentType(ContentType.Application.Json)
                setBody(request)
            }.body()
            latenciesMs += System.currentTimeMillis() - lastStart
            composers.merge(response.composerId, 1, Int::plus)
            finishReasons.merge(response.diagnostics?.finishReason ?: "none", 1, Int::plus)
            response
        }.also { stats ->
            java.io.File("build/deployed-cloud-attempts.txt").apply { parentFile?.mkdirs() }.writeText(attemptLog.toString())
            val sorted = latenciesMs.sorted()
            fun p(q: Double) = sorted[((sorted.size - 1) * q).toInt()]
            stats.note = "url=$baseUrl — composers $composers — finishReason $finishReasons — " +
                grounding.summary() +
                (if (sorted.isEmpty()) "" else " — client latency ms p50=${p(0.5)} p90=${p(0.9)} max=${sorted.last()}") +
                " — answers in evals/build/deployed-cloud-attempts.txt"
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        RouteStats(
            route = "deployed-cloud",
            layer = EvalLayer.PRODUCT_QUALITY,
            collection = CollectionMode.OPTIONAL,
            available = false,
            note = "unreachable: ${exception::class.simpleName}",
        )
    } finally {
        client.close()
    }
}

/**
 * Optional LLM-composed route: constructs an [LlmComposer] from env vars via [selectComposer] and
 * scores it against the same case-specific retrieval as the template route. This produces the
 * `local-llm-compose` scorecard row alongside `local-template`, so the two-row comparison (does
 * LLM composition measurably beat the deterministic template on the judge criteria, at what cost)
 * is a concrete eval finding.
 *
 * The route is OPTIONAL: it only runs when `COACH_LLM_API_KEY` + token prices are set, so the CI
 * grounding gate never depends on a live LLM provider. When unavailable, the scorecard shows the
 * row as optional.
 *
 * Note: the composer is called directly (not via the HTTP server) because the template route
 * already owns the single `testApplication` server config. Both routes exercise the same retrieval
 * → composition → validation pipeline; the only difference is the composer.
 */
private suspend fun evaluateLlmComposed(cases: List<GoldenCase>): RouteStats {
    // A fallback *rate* is four findings wearing one number. Collect why each call fell back, so a
    // 100% row can distinguish "the provider was never reachable" from "the model wrote badly" —
    // the first is a configuration bug and says nothing about the provider at all.
    //
    // Concurrent (see below), so: a thread-safe queue, and a ThreadLocal carrying which case the
    // calling thread is composing. The probe is a property of the shared composer and receives no
    // request, so without the ThreadLocal an accepted output could not be attributed to the
    // position that produced it — and an output nobody can locate cannot be adjudicated.
    val currentCaseId = ThreadLocal<String?>()
    val attempts = ConcurrentLinkedQueue<Pair<String?, ComposeAttempt>>()
    val composer = selectComposer(System.getenv(), TemplateComposer()) { attempts += currentCaseId.get() to it }
    if (composer !is LlmComposer) {
        return RouteStats(
            route = "local-llm-compose",
            layer = EvalLayer.PRODUCT_QUALITY,
            collection = CollectionMode.OPTIONAL,
            available = false,
            note = "COACH_LLM_API_KEY or token prices not set",
        )
    }
    // Report credential shape only, never any of its characters. This diagnoses whitespace or
    // quoting errors without retaining credential material in evaluation artifacts.
    val environment = System.getenv()
    environment["COACH_LLM_API_KEY"]?.let { key ->
        System.err.println(
            "[llm-route] key chars=${key.length} " +
                "trailing_whitespace=${key != key.trim()} quoted=${key.startsWith("'") || key.startsWith("\"")} " +
                "model=${environment["COACH_LLM_MODEL"]} url=${environment["COACH_LLM_API_URL"]}",
        )
    }
    val stats = RouteStats(
        route = "local-llm-compose",
        layer = EvalLayer.PRODUCT_QUALITY,
        collection = CollectionMode.OPTIONAL,
    )
    val (_, passagesByCase) = caseSpecificRetrieval(cases)
    val composedByCase = mapCasesConcurrently(cases) { case ->
        // LlmComposer.compose() does a blocking java.net.http.HttpClient.send() to a real LLM
        // endpoint (PROVIDER_TIMEOUT_MS per request). This route runs in a plain runBlocking in
        // main(), NOT inside testApplication — testApplication's body is wrapped in
        // runTestWithRealTime with a hard 60s ceiling that sequential network calls blow past
        // (UncompletedCoroutinesError: After waiting for 1m).
        currentCaseId.set(case.id)
        try {
            composer.compose(case.toOpeningRequest(), passagesByCase[case.id].orEmpty())
        } finally {
            currentCaseId.remove()
        }
    }
    // Scored in case order, never completion order: the scorecard must not change because the
    // network reordered the responses.
    composedByCase.forEach { (case, composed) ->
        stats.record(
            EvalScorer.scoreOpening(
                case,
                composed.text,
                passageText = passagesByCase[case.id].orEmpty().joinToString(" ") { it.text },
            ),
            retried = false,
            fellBack = composed.composerId != LlmComposer.ID,
            diagnosticScore = null // Local LLM compose skips the HTTP layer
        )
    }
    // Blind-audit input (Layer 4): each accepted LLM answer beside what TemplateComposer writes
    // from the same passages — the text the product shows without a provider. Feed it to
    // `./gradlew :evals:exportAuditPack -Psurface=pairs -Pfile=build/audit-input/local-llm-compose-pairs.jsonl`.
    val template = TemplateComposer()
    AuditCandidates.writePairsFile(
        composedByCase.filter { (_, composed) -> composed.composerId == LlmComposer.ID }.map { (case, composed) ->
            AuditCandidate(
                caseId = case.id,
                surface = "opening-explainer",
                modelText = composed.text,
                baselineText = template.compose(case.toOpeningRequest(), passagesByCase[case.id].orEmpty()).text,
                baselineName = "TemplateComposer",
                modelIdentifier = environment["COACH_LLM_MODEL"].orEmpty(),
                context = buildMap {
                    case.eco?.let { put("eco", it) }
                    put("moves", case.movesSan.joinToString(" "))
                },
            )
        },
        Path.of("build/audit-input/local-llm-compose-pairs.jsonl"),
    )
    // Same reason: the attempt log is sorted back into case order so two runs of the same build
    // produce a diffable file.
    val caseOrder = cases.withIndex().associate { (index, case) -> case.id to index }
    val orderedAttempts = attempts.sortedBy { caseOrder[it.first] ?: Int.MAX_VALUE }
    stats.note = summarizeAttempts(orderedAttempts.map { it.second })
    writeAttemptLog(orderedAttempts)
    return stats
}

/**
 * Runs [transform] over [cases] with bounded concurrency, returning results **in case order**.
 *
 * 100 sequential provider calls at a 20 s ceiling each is a ~20 minute run, which is long enough
 * that the harness stops being run. Bounded rather than unbounded because the provider rate-limits,
 * and a flood of 429s would be recorded as provider errors — i.e. as a quality result, the exact
 * confusion this harness exists to remove.
 *
 * The ordering guarantee is the load-bearing part: everything downstream (the scorecard row, the
 * attempt log) must be identical run to run, or a diff between two runs shows network scheduling
 * rather than a change in behaviour.
 */
internal suspend fun <T> mapCasesConcurrently(
    cases: List<GoldenCase>,
    concurrency: Int = PROVIDER_CONCURRENCY,
    transform: suspend (GoldenCase) -> T,
): List<Pair<GoldenCase, T>> = coroutineScope {
    val semaphore = Semaphore(concurrency)
    cases.map { case ->
        // awaitAll resolves in list order regardless of which call finished first.
        async(Dispatchers.IO) { case to semaphore.withPermit { transform(case) } }
    }.awaitAll()
}

/**
 * How many provider calls are in flight at once. Chosen low enough to stay under a commodity
 * provider's per-minute limit while cutting the run from ~20 minutes to a few. Raise only alongside
 * a check that the run's `provider-error` count did not move — a rate-limit rejection and a bad
 * answer are the same row in this scorecard otherwise. Override with `EVAL_PROVIDER_CONCURRENCY`.
 */
private val PROVIDER_CONCURRENCY =
    System.getenv("EVAL_PROVIDER_CONCURRENCY")?.toIntOrNull()?.takeIf { it > 0 } ?: 8

/** One-line breakdown for the scorecard row, so the number carries its own explanation. */
private fun summarizeAttempts(attempts: List<ComposeAttempt>): String {
    if (attempts.isEmpty()) return "no provider calls recorded"
    val byLabel = attempts.groupingBy(ComposeAttempt::label).eachCount()
    val detail = attempts.firstNotNullOfOrNull { attempt ->
        when (attempt) {
            is ComposeAttempt.ProviderError -> "first error: ${attempt.error}"
            is ComposeAttempt.ValidatorRejected -> "first veto: ${attempt.reason}"
            else -> null
        }
    }
    return listOfNotNull(
        // Which model produced this row. Without it the row is unattributable: the harness reads
        // COACH_LLM_MODEL from whoever ran it, the *deployment* holds its own model in a Fly secret,
        // and the two are routinely different — so a row quoted as "the cloud composer's numbers"
        // may describe a model the deployment has never run.
        "model=${System.getenv("COACH_LLM_MODEL") ?: "unset (gpt-4.1-mini default)"}",
        "reasoning=${System.getenv("COACH_LLM_REASONING_EFFORT") ?: "provider default"}",
        byLabel.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" },
        detail,
        billedOutputTokens(attempts),
        citationTruncation(attempts),
        "raw outputs in evals/build/llm-compose-attempts.txt",
    ).joinToString(" — ")
        // A provider error body is JSON with newlines and pipes in it, and this string is rendered
        // into a markdown table cell — verbatim, it splits the row across several broken lines and
        // takes the rest of the table with it. Flatten, don't truncate: the first error message is
        // the most useful thing in the row.
        .replace(Regex("\\s+"), " ")
        .replace("|", "/")
        .trim()
}

/**
 * P2-1's measurement, taken automatically on every keyed run.
 *
 * The hypothesis is that source ids (~17 characters each, so ~60 of a 280-character instruction
 * budget once three sentences are cited) push the model into running out of room mid-citation, and
 * that this is behind the residual `uncited sentence` rejections. That is a plausible story and
 * plausible stories are what this plan exists to distrust, so the fix — shortening ids at seed time
 * — is gated on the count below being non-trivial rather than on the arithmetic sounding right.
 *
 * Counted, not eyeballed: a raw output whose tail is an unterminated `[…` ran out of budget with a
 * citation half-written; one merely missing a citation did something else.
 */
private fun citationTruncation(attempts: List<ComposeAttempt>): String? {
    val rejected = attempts.filterIsInstance<ComposeAttempt.ValidatorRejected>()
    if (rejected.isEmpty()) return null
    val uncited = rejected.count { it.reason.startsWith("uncited sentence") }
    val midCitation = rejected.count { UNTERMINATED_CITATION.containsMatchIn(it.raw.trimEnd()) }
    return "validator rejections: $uncited uncited, $midCitation ended mid-citation"
}

/** A trailing `[` with no closing bracket: a citation the model started and had no room to finish. */
private val UNTERMINATED_CITATION = Regex("\\[[^\\[\\]]{0,40}$")

/**
 * Measured billed output per provider call, when the provider reports usage.
 *
 * This is the calibration input for [com.example.coachserver.ProviderCostBudget.expectedOutputTokens]
 * — the one number in the cost gate that cannot be derived from the answer's text, because a
 * reasoning model bills deliberation it never returns. Without this line the constant is a guess,
 * and a guessed constant in a gate that silently disables the provider is how the old ceiling-priced
 * budget went unnoticed.
 */
private fun billedOutputTokens(attempts: List<ComposeAttempt>): String? {
    val measured = attempts.mapNotNull(ComposeAttempt::billedOutputTokens).sorted()
    if (measured.isEmpty()) return null
    fun percentile(q: Double) = measured[((measured.size - 1) * q).toInt()]
    return "billed output tokens n=${measured.size} p50=${percentile(0.5)} " +
        "p90=${percentile(0.9)} max=${measured.last()}"
}

/**
 * Records the raw provider output for every call. This is the cheapest diagnostic in the harness
 * and the only one that distinguishes "the validator named the gate" from "here is what the model
 * actually wrote" — the scorecard's aggregate cannot.
 */
private fun writeAttemptLog(attempts: List<Pair<String?, ComposeAttempt>>) {
    val file = java.io.File("build/llm-compose-attempts.txt")
    file.parentFile?.mkdirs()
    file.writeText(
        attempts.joinToString("\n\n") { (caseId, attempt) ->
            // The case id is what makes an accepted output adjudicable: "is this a correct
            // paraphrase or an off-position answer?" is unanswerable without knowing which
            // position it was answering.
            val header = "case=${caseId ?: "unknown"}" +
                (attempt.billedOutputTokens?.let { " billed_output_tokens=$it" } ?: "")
            when (attempt) {
                is ComposeAttempt.BudgetRejected ->
                    "[budget-rejected] $header prompt was ${attempt.promptChars} chars; provider never called"
                // A run that trips this measured the daily spend cap, not the model: the remaining
                // cases never reached a provider. Raise COACH_LLM_MAX_USD_CENTS_PER_DAY for the run
                // rather than reading the row as a quality result.
                is ComposeAttempt.LedgerExhausted ->
                    "[ledger-exhausted] $header spent ${attempt.spentUsdCents}c of ${attempt.capUsdCents}c " +
                        "for the day; provider never called"
                is ComposeAttempt.ProviderError -> "[provider-error] $header ${attempt.error}"
                ComposeAttempt.ProviderEmpty -> "[provider-empty] $header client returned null"
                is ComposeAttempt.ValidatorRejected ->
                    "[validator-rejected] $header ${attempt.reason}\nraw: ${attempt.raw}"
                is ComposeAttempt.Accepted -> "[accepted] $header\n${attempt.text}"
            }
        },
    )
}

/**
 * Builds the case-specific passages used by both the template and LLM-composed routes, keyed by
 * case id so [evaluateLlmComposed] can retrieve passages without going through the HTTP server.
 */
internal fun caseSpecificRetrieval(cases: List<GoldenCase>): Pair<ServerDependencies, Map<String, List<Passage>>> {
    val dependencies = caseSpecificOpeningDependencies(cases)
    val byCase = cases.associate { case ->
        case.id to listOf(
            Passage(
                sourceId = "lichess-${case.eco?.lowercase() ?: "unknown"}-${case.id}",
                title = "${case.eco} opening concepts",
                // MUST be openingConceptsPassage, the same text the template route above retrieves.
                // This used to be the bare tag list ("development, center."), which meant the two
                // scorecard rows were scored against different substrates: `local-template` got
                // prose while `local-llm-compose` got ~2 tokens of chess vocabulary. Since
                // OpeningExplanationValidator requires >=2 content-word overlaps *per sentence*
                // with the cited passage, the LLM row could not pass no matter what the model
                // wrote, and its published pass rate measured the passage, not the provider.
                text = openingConceptsPassage(case.expectedConcepts),
            )
        )
    }
    return dependencies to byCase
}

internal fun GoldenCase.toOpeningRequest() = OpeningExplainRequest(
    fen = fen,
    movesSan = movesSan,
    eco = eco,
    locale = "en-US",
)

internal fun tokenText(chunks: List<AiTokenOrFinal>): String = buildString {
    chunks.forEach { chunk ->
        when (chunk) {
            is AiTokenOrFinal.Token -> append(chunk.text)
            is AiTokenOrFinal.ToolCall -> {}
            is AiTokenOrFinal.Final -> append(chunk.text)
        }
    }
}.trim()

enum class CollectionMode { AUTOMATED, OPTIONAL, MANUAL }

data class RouteStats(
    val route: String,
    val collection: CollectionMode,
    val available: Boolean = true,
    val layer: EvalLayer = EvalLayer.ROUTING_RETRIEVAL_GROUNDING,
    // var, not val: the LLM route can only explain its fallback rate after the run.
    var note: String = "",
    var cases: Int = 0,
    var groundingViolations: Int = 0,
    var fluencyViolations: Int = 0,
    var retries: Int = 0,
    var fallbacks: Int = 0,
    var lengthViolations: Int = 0,
    var diagRetrievalViolations: Int = 0,
    var diagTerminalViolations: Int = 0,
    var diagCorpusViolations: Int = 0,
    var diagnosticsCollected: Int = 0,
) {
    private val readingGrades = mutableListOf<Double>()

    /**
     * Median measured reading grade, or `null` when the route records no scored text (the
     * `route-selection` row scores decisions, not prose). Median rather than mean so one long
     * outlier can't drag the reported figure.
     */
    /**
     * Grade distribution for this route, used to re-derive the [FluencyScorer.FluencySurface]
     * bounds. Not rendered in the scorecard — print it from `main` when recalibrating, and see
     * `docs/benchmarks/on-device-ai/fluency-calibration.md` for the procedure.
     */
    fun gradePercentiles(): String {
        if (readingGrades.isEmpty()) return "$route: no prose"
        val s = readingGrades.sorted()
        fun p(q: Double) = s[((s.size - 1) * q).toInt()]
        return "$route n=${s.size} min=${"%.1f".format(s.first())} p50=${"%.1f".format(p(0.5))} " +
            "p75=${"%.1f".format(p(0.75))} p90=${"%.1f".format(p(0.90))} " +
            "p95=${"%.1f".format(p(0.95))} max=${"%.1f".format(s.last())}"
    }

    val medianReadingGrade: Double?
        get() {
            if (readingGrades.isEmpty()) return null
            val sorted = readingGrades.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
        }

    fun record(score: OutputScore, retried: Boolean, fellBack: Boolean, diagnosticScore: DiagnosticScore? = null) {
        cases++
        if (!score.grounded) groundingViolations++
        if (!score.fluencyCompliant) fluencyViolations++
        if (retried) retries++
        if (fellBack) fallbacks++
        if (score.lengthViolation) lengthViolations++
        readingGrades += score.readingGrade
        if (diagnosticScore != null) {
            diagnosticsCollected++
            if (!diagnosticScore.retrievalCorrect) diagRetrievalViolations++
            if (!diagnosticScore.terminalCorrect) diagTerminalViolations++
            if (!diagnosticScore.corpusReady) diagCorpusViolations++
        }
    }
}

object ScorecardWriter {
    fun render(
        totalCases: Int,
        openingCases: Int,
        stats: List<RouteStats>,
        audits: List<AuditHistoryRecord> = emptyList(),
    ): String = buildString {
        appendLine("# AI coach eval scorecard")
        appendLine()
        appendLine("<!-- Generated by `./gradlew :evals:run`. Do not edit by hand — edits are overwritten.")
        appendLine("     Hand-measured device rows live in ScorecardWriter.MANUAL_ROWS (evals/.../EvalMain.kt). -->")
        appendLine()
        appendLine("> Candidate dataset: $totalCases total cases, $openingCases opening cases. " +
            "Their moves are book moves, not best moves, and their concept labels are read off the board: " +
            "see [golden/label-review-2026-12.md](golden/label-review-2026-12.md).")
        appendLine()
        appendLine(EvalLayer.renderOverviewTable())
        appendLine()
        renderAudits(audits)
        appendLine("## Route scorecard")
        appendLine()
        appendLine(
            "The L2 rows are regression gates, not quality scores. `fake-generator`, `local-template` and " +
                "`local-template-chat` run code-written text over fixture passages built from the case's own labels, " +
                "so 0.0% there means the plumbing works. Model quality is in the blind reviews above and the L4 rows.",
        )
        appendLine()
        appendLine("| Route | Layer | Cases | Grounding violation | Diag retrieval | Diag terminal | Diag corpus | Reading grade | Fluency violation | Retry | Fallback | Length violation | Collection |")
        appendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|")
        stats.forEach { stat ->
            if (stat.available) {
                appendLine(
                    "| ${stat.route} | ${stat.layer.code} | ${stat.cases} | ${percent(stat.groundingViolations, stat.cases)} | " +
                        // "—", not "0.0%", when the row never collected a diagnostic. A row that was
                        // not measured must not read as a clean row — the same rule the absent-row
                        // banner already applies at row granularity, applied at column granularity.
                        // route-selection and book-retrieval never record a DiagnosticScore, so all
                        // three of these printed a reassuring 0.0%.
                        "${diagPercent(stat.diagRetrievalViolations, stat)} | " +
                        "${diagPercent(stat.diagTerminalViolations, stat)} | " +
                        "${diagPercent(stat.diagCorpusViolations, stat)} | " +
                        "${grade(stat.medianReadingGrade)} | " +
                        "${percent(stat.fluencyViolations, stat.cases)} | " +
                        "${percent(stat.retries, stat.cases)} | ${percent(stat.fallbacks, stat.cases)} | " +
                        "${percent(stat.lengthViolations, stat.cases)} | " +
                        // The note was computed for every row and rendered for none of the ones that
                        // ran, so `local-llm-compose` published a bare fallback percentage while the
                        // breakdown that explains it ("provider-error 100" — a dead API key, not a
                        // model verdict) was assembled and dropped on the floor. A number whose
                        // cause is known but unprinted is the same failure as one whose cause is
                        // unknown: the reader draws the wrong conclusion either way.
                        "${stat.collection.name.lowercase()}${stat.note.takeIf(String::isNotBlank)?.let { " ($it)" }.orEmpty()} |",
                )
            } else {
                appendLine("| ${stat.route} | ${stat.layer.code} | — | — | — | — | — | — | — | — | — | — | ${stat.collection.name.lowercase()} (${stat.note}) |")
            }
        }
        MANUAL_ROWS.forEach { appendLine(it.render()) }
        // After the table, never inside it: a banner between rows splits the markdown table in two.
        notCollected(stats)?.let {
            appendLine()
            appendLine(it)
        }
        appendLine()
        appendLine("The scorer is rule-based: move cases use `MoveCoachResponseValidator`; opening cases require all `expectedConcepts` and content shared with the retrieved passage (on `deployed-cloud`, with the passages the response returned, and only the concepts those passages support); multi-turn chat cases require at least one expected concept per turn (the no-drift check). No judge model is used.")
    }

    /** Every recorded blind review, failures included, so the reader sees the gate say no. */
    private fun StringBuilder.renderAudits(audits: List<AuditHistoryRecord>) {
        if (audits.isEmpty()) return
        appendLine("## Blind reviews")
        appendLine()
        appendLine(
            "A model ships only if a reviewer who can't see which text is which prefers it to the " +
                "deterministic line on more than half of the decided pairs, over at least 100 pairs, with no more " +
                "hallucinations. The reviewer is a Claude model, never the model under review; no person checked its " +
                "flags. Every recorded review is listed, oldest first.",
        )
        appendLine()
        appendLine("| Date | Model | Reviewed | Model / baseline / tie | Hallucinations (model / baseline) | Reviewer | Verdict |")
        appendLine("|---|---|---:|---:|---:|---|---|")
        audits.forEach {
            appendLine(
                "| ${it.recordedOn} | ${it.modelIdentifiers.joinToString()} | ${it.reviewed} | " +
                    "${it.modelWins} / ${it.baselineWins} / ${it.ties} | " +
                    "${it.modelHallucinations} / ${it.baselineHallucinations} | " +
                    "${it.reviewers.joinToString().ifEmpty { "(unsigned)" }} | ${it.verdict} |",
            )
        }
        appendLine()
    }

    /**
     * A prominent "this was not measured" banner for every route that did not run.
     *
     * Mirrors the CI skip-detector on `OpeningRetrievalGroundingTest`: a suite that silently skips
     * is indistinguishable from one that passes, and a scorecard row rendered as a line of dashes
     * reads as "clean" to everyone who is not looking for it. The two cloud rows are exactly the
     * ones that go missing — they need a provider key and a deployment that CI does not have — so
     * their absence has to be stated rather than implied.
     */
    private fun notCollected(stats: List<RouteStats>): String? {
        val missing = stats.filterNot(RouteStats::available)
        if (missing.isEmpty()) return null
        return buildString {
            appendLine("> ⚠️ **Not collected in this run** — these rows are absent, not clean:")
            appendLine(">")
            missing.forEach { appendLine("> - `${it.route}` — ${it.note}") }
        }.trimEnd()
    }

    /**
     * A hand-measured device row.
     *
     * On-device routes can't run in CI — they need real hardware — so their numbers are transcribed
     * here from `docs/benchmarks/on-device-ai/move-coach-benchmark-schema.md`. **This list is the
     * only place to edit them.** `evals/scorecard.md` is generated: editing the markdown directly
     * works until the next `:evals:run`, which silently overwrites it. That is exactly how the
     * `cactus-android` row spent a week reporting "100% fallback, root cause open" after the real
     * figure had become 0/10, and how a hand-added `aicore-nano-fast` row would have vanished.
     *
     * Percentages are strings, not computed, because there is no `CaseScore` to aggregate — the runs
     * happened on a phone. Keep the `—` convention for "not measured" so the column still parses.
     *
     * **Cell count must match the header.** These rows are rendered by hand, so a new column added
     * to the automated rows above does not reach them — it silently shifts every manual value one
     * column left. That happened once: the three `Diag` columns landed after `Grounding violation`
     * and every manual row published its reading grade under `Diag retrieval` and its fluency
     * figure under `Diag terminal`. `ScorecardWriterTest` now fails on any row whose cell count
     * differs from the header's. [fluencyViolation] is `—` because these runs predate the fluency
     * scorer and were transcribed from device output, not re-scored.
     *
     * The `Diag` cells are always `—`: they score the server's `CloudDiagnostics` event, and a
     * device run has no server to emit one.
     */
    private data class ManualRow(
        val route: String,
        val cases: String,
        val groundingViolation: String,
        val retry: String,
        val fallback: String,
        val lengthViolation: String,
        val note: String,
        val fluencyViolation: String = "—",
        val readingGrade: String = "—",
        val layer: EvalLayer = EvalLayer.PRODUCT_QUALITY,
    ) {
        fun render(): String =
            "| $route | ${layer.code} | $cases | $groundingViolation | — | — | — | $readingGrade | $fluencyViolation | " +
                "$retry | $fallback | $lengthViolation | manual ($note) |"
    }

    private val MANUAL_ROWS = listOf(
        // The December rows are the runs that passed their blind reviews. They sit beside the
        // August rows rather than replacing them, because published articles quote the August ones.
        ManualRow(
            route = "mlkit-aicore-full (2026-12)",
            cases = "300", groundingViolation = "43.0%", retry = "0.0%",
            fallback = "—", lengthViolation = "0.0%", fluencyViolation = "20.7%",
            note = "Pixel 10 Pro XL / Android 17, Gemini Nano (`nano-v4-full`), three passes over the " +
                "100 cases, 2026-12-13 — TTFT median 326 ms, complete median 671 ms. The validator showed " +
                "171 of 300 answers; on the other 129 the player sees the deterministic line. 122 of those " +
                "129 repeated the prompt. A stricter validator than August's, so the two rates don't compare",
        ),
        ManualRow(
            route = "foundation-models-ios (2026-12)",
            cases = "297", groundingViolation = "50.5%", retry = "0.0%",
            fallback = "—", lengthViolation = "0.0%", fluencyViolation = "15.5%",
            note = "iPhone 18 Pro Max Simulator / iOS 27.0, three passes, 2026-12-12, 3 more rows refused " +
                "by the model's guardrails — complete median 910 ms. Rescored with today's validator, which " +
                "shows 147 of 297; the one it was reviewed with showed 162. 127 of the 150 rejections " +
                "repeated the prompt",
        ),
        ManualRow(
            route = "cactus-android",
            cases = "10", groundingViolation = "0.0%", retry = "0.0%",
            fallback = "0.0%", lengthViolation = "0.0%",
            note = "Galaxy Z Fold3 + Pixel 10 Pro XL, gemma3-270m, 5 runs each, 2026-07-31 — " +
                "was 60%/80% fallback until the JSON schema came out of the prompt; the model had " +
                "been returning the schema's own placeholder strings as values",
        ),
        // Superseded rows are deleted, not left with a caveat. The n=10 `aicore-nano-fast` and n=1
        // `foundation-models-ios` rows that stood here measured three of our own bugs — a client
        // config that asks for a model variant the device does not provision, a terminal `Final`
        // event that appended the answer to itself, and a bench runner that passed no facts — plus
        // a length rule that rejected rather than trimmed. Their notes said "re-measure before
        // trusting this row"; the re-measurement happened (#137), so the honest move is to publish
        // it rather than to keep a corrected-but-wrong number under a warning nobody reads. The
        // articles quote the rows below; a reader who follows the repo link must not find 0.0%
        // grounded next to a published 91/100.
        ManualRow(
            route = "mlkit-aicore-full",
            cases = "100", groundingViolation = "9.0%", retry = "0.0%",
            fallback = "0.0%", lengthViolation = "1.0%", fluencyViolation = "79.0%",
            note = "Pixel 10 Pro XL / Android 16, Gemini Nano (`nano-v3`) via ML Kit, one pass over " +
                "the 100-case golden set, 2026-08-15 — init 444–734 ms, TTFT median 610 ms, complete " +
                "median 4.4 s, no download. Grounding rejections: 7 × a causal clause about the " +
                "engine's preferred move, which the facts never supply; 1 × unsupported claim; " +
                "1 × the player's own hanging piece credited to the opponent. Scored by " +
                "`:evals:scoreDeviceRun`, which cross-checks every verdict against the device's own " +
                "validator. Supersedes the n=10 `aicore-nano-fast` row, which used " +
                "`preference = FAST` — the one variant this device does not provision",
        ),
        ManualRow(
            route = "foundation-models-ios",
            cases = "100", groundingViolation = "25.0%", retry = "0.0%",
            fallback = "0.0%", lengthViolation = "0.0%", fluencyViolation = "39.0%",
            note = "iPhone 17 Pro Simulator / iOS 26.5 on an Apple Silicon host, one pass over the " +
                "same 100 cases with the facts assessed once on the Pixel and replayed, 2026-08-15 — " +
                "complete median 650 ms, answer length median 68 chars. Grounding rejections: " +
                "19 × repeated the prompt's own baseline sentence; 3 × named a piece other than the " +
                "one moved; 2 × restated without explaining; 1 × the player's own hanging piece " +
                "credited to the opponent. Supersedes the n=1 row that recorded a single correct " +
                "sentence about `e4`; across 100 positions that pattern does not hold",
        ),
        ManualRow(
            route = "deterministic-coach",
            cases = "100", groundingViolation = "28.0%", retry = "0.0%",
            fallback = "0.0%", lengthViolation = "0.0%", fluencyViolation = "0.0%",
            note = "The baseline both rows above are scored against, same 100 cases, 2026-08-15 — " +
                "computed on-device in microseconds with no model and no download. **17 of its 28 " +
                "rejections are `isEchoedPrompt` firing on the column against itself**: this line " +
                "*is* the prompt's baseline sentence, so a rule written to catch copying cannot " +
                "score the thing being copied. Discounting those it is ~11%. The remaining 11 are " +
                "lines carrying no `CONCEPT_VOCAB` word, a real if small gap in `DeterministicCoach`",
        ),
    )

    private fun percent(value: Int, total: Int): String =
        if (total == 0) "—" else "${((value * 1000.0 / total).roundToInt() / 10.0)}%"

    /**
     * Diagnostic columns are denominated in *diagnostics collected*, not cases. A row that ran 724
     * cases and collected zero diagnostics has no diagnostic result — printing `0.0%` there claims a
     * clean measurement that was never taken.
     */
    private fun diagPercent(value: Int, stat: RouteStats): String =
        if (stat.diagnosticsCollected == 0) "—" else percent(value, stat.diagnosticsCollected)

    /**
     * Median Flesch-Kincaid grade. Reported so the [FluencyScorer.FluencySurface] bounds stay
     * auditable — a pass rate alone can't show that a bound has drifted away from the text.
     */
    private fun grade(value: Double?): String =
        if (value == null) "—" else "${(value * 10.0).roundToInt() / 10.0}"
}
