package com.example.coachserver

import com.example.coachapi.ApiError
import com.example.coachapi.ChatStreamEvent
import com.example.coachapi.CorpusDiagnostics
import com.example.coachapi.MoveCoachTelemetryReport
import com.example.coachapi.OpeningExplainRequest
import com.example.coachapi.PositionChatRequest
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.plugins.origin
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray
import java.net.URI
import java.net.http.HttpClient
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    val environment = System.getenv()
    val retrieval = RetrievalRuntime.load(environment)
    // ONE ledger for the whole process, for the same reason there is one RetrievalRuntime: both
    // factories below would otherwise build their own, and two half-caps over one provider bill is
    // not the cap the operator configured.
    val spendLedger = SpendLedger.fromEnvironment(environment)
    println("Provider spend cap: ${spendLedger.maxUsdCentsPerWindow}c per day")
    val dependencies = defaultDependencies(environment, retrieval, spendLedger)
    val chatService = runCatching { defaultChatDependencies(environment, retrieval, spendLedger) }.getOrNull()
    embeddedServer(
        factory = Netty,
        configure = {
            connector {
                host = "0.0.0.0"
                port = environment["PORT"]?.toIntOrNull() ?: 8080
            }
            // Ktor Netty's default responseWriteTimeoutSeconds (10s) is *shorter* than the SSE
            // heartbeat interval below and shorter than retrieval + a "thinking" LLM's
            // time-to-first-token can take. Netty was force-closing the position-chat connection
            // before either a real token or a heartbeat comment line could be written, which
            // surfaced as "connection closed before message completed" instead of the graceful
            // fallback the composer intends. Widen it well past CHAT_PROVIDER_TIMEOUT_MS.
            responseWriteTimeoutSeconds = 60
        },
    ) {
        val allowedOrigins = environment["COACH_ALLOWED_ORIGINS"]
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?.toSet()
            .orEmpty()
        openingCoachModule(
            dependencies = dependencies,
            chatService = chatService,
            allowedOrigins = allowedOrigins,
            trustFlyClientIp = environment["FLY_APP_NAME"] != null,
        )
    }.start(wait = true)
}

fun Application.openingCoachModule(
    dependencies: ServerDependencies,
    chatService: PositionChatService? = null,
    allowedOrigins: Set<String> = emptySet(),
    rateLimiter: RequestRateLimiter = FixedWindowRateLimiter(),
    trustFlyClientIp: Boolean = false,
    releaseVersion: String = dependencies.releaseVersion,
    corpusStatusReader: CorpusStatusReader = dependencies.corpusStatusReader,
    telemetryStores: MoveCoachTelemetryStores = MoveCoachTelemetryStores(),
    // Its own limiter, so a phone's reports can never use up the per-IP allowance its chat needs.
    telemetryRateLimiter: RequestRateLimiter = FixedWindowRateLimiter(maxRequests = 60),
    telemetryLog: (String) -> Unit = ::println,
) {
    val logger = environment.log
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = false })
    }
    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ApiError("invalid_request", cause.message ?: "invalid request"))
        }
        exception<SerializationException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ApiError("invalid_request", cause.message ?: "invalid JSON"))
        }
        exception<Throwable> { call, cause ->
            logger.error("Opening explainer failed", cause)
            call.respond(HttpStatusCode.InternalServerError, ApiError("internal_error", "opening explanation failed"))
        }
    }
    if (allowedOrigins.isNotEmpty()) {
        install(CORS) {
            allowMethod(io.ktor.http.HttpMethod.Post)
            allowHeader(io.ktor.http.HttpHeaders.ContentType)
            allowedOrigins.forEach { host -> allowHost(host, schemes = listOf("http", "https")) }
        }
    }

    val service = OpeningService(dependencies)
    routing {
        get("/health") {
            call.respond(HealthReport("ok", releaseVersion, corpusStatusReader.readOrUnavailable()))
        }
        post("/v1/openings/explain") {
            if ((call.request.contentLength() ?: 0L) > MAX_REQUEST_BYTES) {
                call.respond(HttpStatusCode.PayloadTooLarge, ApiError("request_too_large", "request body is too large"))
                return@post
            }
            if (!rateLimiter.tryAcquire(call.rateLimitKey(trustFlyClientIp))) {
                call.respond(HttpStatusCode.TooManyRequests, ApiError("rate_limited", "too many requests"))
                return@post
            }
            val bytes = call.receiveChannel().readRemaining(MAX_REQUEST_BYTES + 1).readByteArray()
            if (bytes.size > MAX_REQUEST_BYTES) {
                call.respond(HttpStatusCode.PayloadTooLarge, ApiError("request_too_large", "request body is too large"))
                return@post
            }
            call.respond(service.explain(REQUEST_JSON.decodeFromString<OpeningExplainRequest>(bytes.decodeToString())))
        }
        // Anonymous performance reports from builds that run an on-device model behind the Move
        // Coach (the iOS and Android apps). No identifier, no position, no text: see
        // MoveCoachTelemetryReport for the fields and MoveCoachTelemetryRules for what is refused.
        // Each accepted report is logged as one `move-coach-telemetry {json}` line and counted in
        // the summary served by the GET below. The client's IP is used for rate limiting only and
        // is never logged or stored with a report.
        post("/v1/telemetry/move-coach") {
            if ((call.request.contentLength() ?: 0L) > MAX_TELEMETRY_BYTES) {
                call.respond(HttpStatusCode.PayloadTooLarge, ApiError("request_too_large", "request body is too large"))
                return@post
            }
            if (!telemetryRateLimiter.tryAcquire(call.rateLimitKey(trustFlyClientIp))) {
                call.respond(HttpStatusCode.TooManyRequests, ApiError("rate_limited", "too many requests"))
                return@post
            }
            val bytes = call.receiveChannel().readRemaining(MAX_TELEMETRY_BYTES + 1).readByteArray()
            if (bytes.size > MAX_TELEMETRY_BYTES) {
                call.respond(HttpStatusCode.PayloadTooLarge, ApiError("request_too_large", "request body is too large"))
                return@post
            }
            val report = TELEMETRY_JSON.decodeFromString<MoveCoachTelemetryReport>(bytes.decodeToString())
            MoveCoachTelemetryRules.violation(report)?.let { field ->
                call.respond(HttpStatusCode.BadRequest, ApiError("invalid_request", "invalid $field"))
                return@post
            }
            telemetryStores.record(report)
            telemetryLog("move-coach-telemetry ${TELEMETRY_JSON.encodeToString(report)}")
            call.respond(HttpStatusCode.NoContent)
        }
        get("/v1/telemetry/move-coach") {
            val platform = call.request.queryParameters["platform"]
            val summary = telemetryStores.summary(platform)
            if (summary == null) {
                call.respond(HttpStatusCode.BadRequest, ApiError("invalid_request", "invalid platform"))
                return@get
            }
            call.respond(summary)
        }
        // Interactive, multi-turn, token-streaming chat about a single position. Uses genuine SSE
        // wire format (`data: <json>\n\n`) over a chunked `respondBytesWriter` response rather than
        // the ktor SSE plugin: the plugin's `sse { }` route builder is GET-only, but chat needs to
        // POST a request body (FEN + bounded history). Verified against **Ktor 3.5.0**: all four
        // `io.ktor.server.sse.RoutingKt.sse` overloads take only (Route, [path], handler) with no
        // method parameter, and the bytecode binds `HttpMethod.Get` directly. Recheck on the next
        // bump. Corollary: 3.5's `Heartbeat.eventProvider` is a property of the plugin's
        // ServerSSESession, so it is unreachable from this route — the hand-rolled `: keep-alive`
        // writer below stays. Cancelling the collecting Job closes the
        // writer and aborts the underlying provider stream (see KtorStreamingChatClient on the app
        // side). Validation runs on the accumulated text at stream end; a failure emits a final
        // `fallback` event carrying deterministic text instead of `done`.
        if (chatService != null) {
            post("/v1/positions/chat/stream") {
                if ((call.request.contentLength() ?: 0L) > MAX_REQUEST_BYTES) {
                    call.respond(HttpStatusCode.PayloadTooLarge, ApiError("request_too_large", "request body is too large"))
                    return@post
                }
                if (!rateLimiter.tryAcquire(call.rateLimitKey(trustFlyClientIp))) {
                    call.respond(HttpStatusCode.TooManyRequests, ApiError("rate_limited", "too many requests"))
                    return@post
                }
                val bytes = call.receiveChannel().readRemaining(MAX_REQUEST_BYTES + 1).readByteArray()
                if (bytes.size > MAX_REQUEST_BYTES) {
                    call.respond(HttpStatusCode.PayloadTooLarge, ApiError("request_too_large", "request body is too large"))
                    return@post
                }
                val request = REQUEST_JSON.decodeFromString<PositionChatRequest>(bytes.decodeToString())
                val stream = chatService.chat(request)
                call.respondBytesWriter(contentType = ContentType.Text.EventStream) {
                    // Retrieval + a "thinking" LLM model can both run for many seconds before the
                    // first token is ready, during which this writer sends nothing at all. An
                    // intermediary (Fly's edge proxy, in production) can treat a fully idle backend
                    // connection as stalled and sever it — which surfaces to the client as an abrupt
                    // disconnect instead of the graceful fallback the composer would otherwise send.
                    // A periodic SSE comment line (`:`-prefixed, spec-defined as ignorable) keeps the
                    // connection visibly alive without affecting event parsing on either client.
                    coroutineScope {
                        val heartbeat = launch {
                            while (isActive) {
                                delay(SSE_HEARTBEAT_INTERVAL_MS)
                                writeStringUtf8(": keep-alive\n\n")
                            }
                        }
                        try {
                            stream.collect { chunk ->
                                writeStringUtf8("data: ${REQUEST_JSON.encodeToString(chunk.toEvent())}\n\n")
                            }
                        } finally {
                            heartbeat.cancel()
                        }
                    }
                }
            }
        }
    }
}

/** One immutable text index shared by opening explanations and position chat. */
class RetrievalRuntime(
    val passageRepository: PassageRetriever,
    val corpusStatusReader: CorpusStatusReader,
) {
    companion object {
        fun load(environment: Map<String, String>): RetrievalRuntime {
            val index = CorpusIndexFile.read(
                Path.of(environment["COACH_CORPUS_INDEX"] ?: BuildCorpusIndexMain.DEFAULT_INDEX_PATH),
            )
            println("Corpus index loaded: rows=${index.manifest.expectedRowCount} version=${index.manifest.version} retrieval=bm25")
            return RetrievalRuntime(InMemoryPassageRepository(index), IndexCorpusStatusReader(index))
        }
    }
}

fun defaultDependencies(
    environment: Map<String, String>,
    retrieval: RetrievalRuntime = RetrievalRuntime.load(environment),
    /**
     * Pass the *same* instance to [defaultChatDependencies]. The default builds a fresh ledger for
     * callers that only need one surface (tests); `main` builds one and hands it to both.
     */
    spendLedger: SpendLedger = SpendLedger.fromEnvironment(environment),
): ServerDependencies {
    val template = TemplateComposer()
    // Mirrors the chat composer's `chat-provider-failed` line. Without it a configured LLM composer
    // that fails every call is indistinguishable from one that was never configured: both serve
    // `composerId = template-v1` and neither leaves a trace. Accepted calls are not logged — only
    // the downgrades, which are the ones nobody would otherwise notice.
    val composer = selectComposer(environment, template, spendLedger) { attempt ->
        when (attempt) {
            is ComposeAttempt.BudgetRejected ->
                println("opening-provider-skipped budget: prompt ${attempt.promptChars} chars, no call made")
            is ComposeAttempt.LedgerExhausted ->
                if (SpendLedger.isLoggableRefusal(attempt.refusalsInWindow)) {
                    println(
                        "opening-provider-skipped ledger: spent ${"%.2f".format(attempt.spentUsdCents)}c of " +
                            "${"%.2f".format(attempt.capUsdCents)}c today, " +
                            "${attempt.refusalsInWindow} refused so far",
                    )
                } else {
                    Unit
                }
            is ComposeAttempt.ProviderError -> println("opening-provider-failed ${attempt.error}")
            ComposeAttempt.ProviderEmpty -> println("opening-provider-empty")
            is ComposeAttempt.ValidatorRejected ->
                println("opening-validation-rejected ${attempt.reason} | raw=${attempt.raw.take(300)}")
            is ComposeAttempt.Accepted -> Unit
        }
    }
    return ServerDependencies(
        passageRepository = retrieval.passageRepository,
        composer = composer,
        releaseVersion = environment["RELEASE_VERSION"] ?: environment["FLY_IMAGE_REF"] ?: "unknown",
        corpusStatusReader = retrieval.corpusStatusReader,
        includeRawDiagnostics = environment["COACH_DIAGNOSTICS_RAW"] == "1",
    )
}

/**
 * Builds the position-chat service. Takes the *same* [RetrievalRuntime] the opening explainer uses
 * — one BM25 index — and constructs a streaming LLM composer under the same `COACH_LLM_*`
 * config precedence; without a key + prices it falls back to [TemplateChatComposer].
 */
fun defaultChatDependencies(
    environment: Map<String, String>,
    retrieval: RetrievalRuntime = RetrievalRuntime.load(environment),
    /** The instance [defaultDependencies] was given — see the note there. */
    spendLedger: SpendLedger = SpendLedger.fromEnvironment(environment),
): PositionChatService {
    val composer = selectChatComposer(environment, TemplateChatComposer(), spendLedger)
    return PositionChatService(
        ChatServerDependencies(
            passageRepository = retrieval.passageRepository,
            streamingChatComposer = composer,
            releaseVersion = environment["RELEASE_VERSION"] ?: environment["FLY_IMAGE_REF"] ?: "unknown",
            corpusStatusReader = retrieval.corpusStatusReader,
            includeRawDiagnostics = environment["COACH_DIAGNOSTICS_RAW"] == "1"
        ),
    )
}

/**
 * Selects the streaming chat composer from environment variables, mirroring [selectComposer] for
 * the opening explainer. Returns [fallback] (the deterministic [TemplateChatComposer]) when
 * `COACH_LLM_API_KEY` is absent or the token prices needed to enforce the cost budget are
 * missing/negative. Exposed for unit testing the env-gating without a database.
 */
fun selectChatComposer(
    environment: Map<String, String>,
    fallback: TemplateChatComposer,
    spendLedger: SpendLedger = SpendLedger.fromEnvironment(environment),
): StreamingChatComposer {
    val apiKey = environment["COACH_LLM_API_KEY"]?.takeIf(String::isNotBlank) ?: return fallback
    val inputPrice = environment["COACH_LLM_INPUT_USD_PER_MILLION"]?.toDoubleOrNull()
    val outputPrice = environment["COACH_LLM_OUTPUT_USD_PER_MILLION"]?.toDoubleOrNull()
    if (inputPrice == null || outputPrice == null || inputPrice < 0.0 || outputPrice < 0.0) {
        return fallback
    }
    val maxUsdCents = environment["COACH_LLM_MAX_USD_CENTS"]?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?: DEFAULT_LLM_MAX_USD_CENTS
    return LlmChatComposer(
        client = OpenAiCompatibleStreamingLlmClient(
            apiKey = apiKey,
            endpoint = URI(environment["COACH_LLM_API_URL"] ?: "https://api.openai.com/v1/chat/completions"),
            model = environment["COACH_LLM_MODEL"] ?: "gpt-4.1-mini",
            reasoningEffort = environment["COACH_LLM_REASONING_EFFORT"]?.trim()?.takeIf(String::isNotBlank),
            httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(PROVIDER_TIMEOUT_MS))
                .build(),
            requestTimeout = Duration.ofMillis(CHAT_PROVIDER_TIMEOUT_MS),
        ),
        fallback = fallback,
        budget = ProviderCostBudget(
            maxUsdCents = maxUsdCents,
            inputUsdPerMillionTokens = inputPrice,
            outputUsdPerMillionTokens = outputPrice,
        ),
        maxOutputTokens = parseChatMaxOutputTokens(environment),
        ledger = spendLedger,
    )
}

/**
 * Reads `COACH_LLM_CHAT_MAX_OUTPUT_TOKENS`, falling back to [LlmChatComposer.DEFAULT_MAX_OUTPUT_TOKENS]
 * when unset or not a positive integer. Raise past the default when the configured model needs more
 * reasoning-token headroom (see the maxOutputTokens comment on [LlmChatComposer]) — but raise
 * `COACH_LLM_MAX_USD_CENTS` alongside it, or the larger budget will just push every turn over the
 * cost ceiling into the template fallback. Exposed for unit testing without a database.
 */
fun parseChatMaxOutputTokens(environment: Map<String, String>): Int =
    environment["COACH_LLM_CHAT_MAX_OUTPUT_TOKENS"]?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?: LlmChatComposer.DEFAULT_MAX_OUTPUT_TOKENS

/**
 * Selects the LLM text composer from environment variables. Returns the deterministic
 * [TemplateComposer] (the `fallback`) when `COACH_LLM_API_KEY` is absent or when the token prices
 * needed to enforce the cost budget are missing/negative. Otherwise constructs an [LlmComposer]
 * wrapping an OpenAI-compatible HTTP client (base URL, model, key from env — provider-shaped, not
 * tied to any vendor). Exposed for unit testing the env-gating without a database.
 */
fun selectComposer(
    environment: Map<String, String>,
    fallback: TemplateComposer,
    spendLedger: SpendLedger = SpendLedger.fromEnvironment(environment),
    // Declared before `probe` on purpose: `probe` must stay last so the existing trailing-lambda
    // call sites (`selectComposer(env, template) { … }`, including the eval harness) keep compiling.
    probe: (ComposeAttempt) -> Unit = {},
): TextComposer {
    val apiKey = environment["COACH_LLM_API_KEY"]?.takeIf(String::isNotBlank) ?: return fallback
    val inputPrice = environment["COACH_LLM_INPUT_USD_PER_MILLION"]?.toDoubleOrNull()
    val outputPrice = environment["COACH_LLM_OUTPUT_USD_PER_MILLION"]?.toDoubleOrNull()
    if (inputPrice == null || outputPrice == null || inputPrice < 0.0 || outputPrice < 0.0) {
        return fallback
    }
    // Per-request cost cap, in USD cents (0.2 = 0.2 cents = $0.002). It bounds the *expected* cost
    // of one call — see ProviderCostBudget, which used to charge the 2048-token ceiling instead and
    // therefore rejected every request at this very default. Override via COACH_LLM_MAX_USD_CENTS
    // for an expensive model; the arithmetic is in README step 9.
    val maxUsdCents = environment["COACH_LLM_MAX_USD_CENTS"]?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?: DEFAULT_LLM_MAX_USD_CENTS
    return LlmComposer(
        client = OpenAiCompatibleLlmClient(
            apiKey = apiKey,
            endpoint = URI(environment["COACH_LLM_API_URL"] ?: "https://api.openai.com/v1/chat/completions"),
            model = environment["COACH_LLM_MODEL"] ?: "gpt-4.1-mini",
            reasoningEffort = environment["COACH_LLM_REASONING_EFFORT"]?.trim()?.takeIf(String::isNotBlank),
            httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(PROVIDER_TIMEOUT_MS))
                .build(),
            requestTimeout = Duration.ofMillis(PROVIDER_TIMEOUT_MS),
        ),
        fallback = fallback,
        budget = ProviderCostBudget(
            maxUsdCents = maxUsdCents,
            inputUsdPerMillionTokens = inputPrice,
            outputUsdPerMillionTokens = outputPrice,
        ),
        probe = probe,
        maxOutputTokens = environment["COACH_LLM_MAX_OUTPUT_TOKENS"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: LlmComposer.DEFAULT_MAX_OUTPUT_TOKENS,
        ledger = spendLedger,
    )
}

private fun requireEnvironment(environment: Map<String, String>, name: String): String =
    requireNotNull(environment[name]?.takeIf(String::isNotBlank)) { "$name must be set" }

/**
 * The per-caller key every rate limiter uses. On Fly the socket peer is Fly's edge proxy, so the
 * proxy's `Fly-Client-IP` header is trusted there (and shape-checked); anywhere else it could be
 * forged, so the socket address is used.
 */
private fun ApplicationCall.rateLimitKey(trustFlyClientIp: Boolean): String =
    if (trustFlyClientIp) {
        request.headers[FLY_CLIENT_IP_HEADER]
            ?.takeIf { it.length <= 45 && it.all { char -> char.isDigit() || char in ".:abcdefABCDEF" } }
            ?: request.origin.remoteHost
    } else {
        request.origin.remoteHost
    }

fun interface RequestRateLimiter {
    fun tryAcquire(key: String): Boolean
}

class FixedWindowRateLimiter(
    private val maxRequests: Int = 30,
    private val windowMillis: Long = 60_000,
    private val maxEntries: Int = 10_000,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : RequestRateLimiter {
    private data class Window(val startedAt: Long, val count: Int)
    private val windows = ConcurrentHashMap<String, Window>()
    private val acquisitions = AtomicInteger()

    init {
        require(maxRequests > 0 && windowMillis > 0 && maxEntries > 0)
    }

    override fun tryAcquire(key: String): Boolean {
        var accepted = false
        val now = nowMillis()
        if (acquisitions.incrementAndGet() % CLEANUP_INTERVAL == 0) {
            windows.entries.removeIf { now - it.value.startedAt >= windowMillis }
        }
        if (!windows.containsKey(key) && windows.size >= maxEntries) {
            windows.entries.minByOrNull { it.value.startedAt }?.let { windows.remove(it.key, it.value) }
        }
        windows.compute(key) { _, current ->
            when {
                current == null || now - current.startedAt >= windowMillis -> {
                    accepted = true
                    Window(now, 1)
                }
                current.count < maxRequests -> {
                    accepted = true
                    current.copy(count = current.count + 1)
                }
                else -> current
            }
        }
        return accepted
    }
}

private const val MAX_REQUEST_BYTES = 16 * 1024L
/** A report is ~400 bytes; 2 KiB leaves room for a newer app's extra fields and nothing else. */
private const val MAX_TELEMETRY_BYTES = 2 * 1024L

// The one-shot explainer's provider ceiling. 5 s was too tight to be measuring the model: a 70B
// class model on a commodity inference host answers in roughly 2-6 s, so a meaningful share of
// calls timed out inside java.net.http and surfaced — via runCatching{}.getOrNull() — as an
// ordinary "fell back to template" row. A benchmark run against that reports the timeout as a
// quality result. Overridable so a slower model can be evaluated without a rebuild; the app's own
// request ceiling is well above it.
private val PROVIDER_TIMEOUT_MS =
    System.getenv("COACH_LLM_TIMEOUT_MS")?.toLongOrNull()?.takeIf { it > 0 } ?: 20_000L
// Chat streams token-by-token, so it gets a longer per-request ceiling than the one-shot explainer
// — but not an unbounded one. This is deliberately aligned with AiRoutePolicies.positionChat's
// completeMs (20 s): past that the client has already given up on the turn being worth waiting for,
// and the composer's timeout downgrade produces *deterministic boilerplate*, which is a worse
// outcome to wait 30 s for than an error. Measured at 30 s: a silent flip to template-chat-v1 at
// 30.36 s against a 5 s median for the LLM path. Any change here should move with that policy
// constant, and the failure is logged by LlmChatComposer (`chat-provider-failed`).
private const val CHAT_PROVIDER_TIMEOUT_MS = 20_000L
// Well under any proxy idle-connection timeout we'd plausibly sit behind (Fly's edge included).
private const val SSE_HEARTBEAT_INTERVAL_MS = 15_000L

/**
 * Default per-request LLM cost ceiling, in USD cents. Overridable via COACH_LLM_MAX_USD_CENTS.
 *
 * Raised from 0.2c once [ProviderCostBudget.expectedOutputTokens] was measured rather than assumed:
 * a thinking model bills ~1400 output tokens for a 2-3 sentence answer, which is ~0.25c at
 * gpt-4.1-mini prices and ~1.15c at gemini-3.6-flash prices. At 0.2c the *correct* estimate would
 * have refused both, reproducing the original failure (every call skipped before the network, the
 * template served silently) from the opposite direction. Sized to admit a commodity thinking model
 * and to stay a real rail: 1.5c is roughly $1.50 per 100-case eval run.
 */
private const val DEFAULT_LLM_MAX_USD_CENTS = 1.5
private const val FLY_CLIENT_IP_HEADER = "Fly-Client-IP"
private const val CLEANUP_INTERVAL = 256
private val REQUEST_JSON = Json { ignoreUnknownKeys = false }
// Lenient where REQUEST_JSON is strict: a newer app adding a report field must still be counted by
// an older server, and the unknown field is dropped rather than logged.
private val TELEMETRY_JSON = Json { ignoreUnknownKeys = true }
