package com.example.coachserver

import com.example.coachapi.ChatTurn
import com.example.coachapi.Passage
import com.example.coachapi.PositionChatRequest
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The chat route's spend-ledger reservation is settled against the usage the provider streams back.
 *
 * Before this, the streaming client never asked for usage, so every chat was charged at the
 * expected 1,400 output tokens. Gemini 3.8 at `low` reasoning bills a fraction of that, so the
 * 250c/day cap tripped about 8x before the real spend did. These run the production client against
 * a local HTTP server, because the property under test is a request field and a response shape. A
 * fake [StreamingLlmClient] would pass whether or not either reached the wire.
 */
class ChatUsageSettlementTest {
    private val answer = listOf(
        "Both king pawns contest the center ",
        "and open development lines [c20]. ",
        "Central control supports early piece development toward key squares [c20].",
    )
    private val passages = listOf(Passage("c20", "King's Pawn Game", answer.joinToString("").replace(" [c20]", "")))
    private val request = PositionChatRequest(
        fen = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2",
        movesSan = listOf("e4", "e5"),
        eco = "C20",
        userMessage = "Why develop pieces?",
    )
    private val budget = ProviderCostBudget(maxUsdCents = 1.5, inputUsdPerMillionTokens = 1.5, outputUsdPerMillionTokens = 7.5)

    @Test
    fun `the stream request asks the provider for usage`() {
        val bodies = withProvider(geminiStream()) { environment, _ -> chat(environment) }

        val payload = Json.parseToJsonElement(bodies.single()).jsonObject
        assertEquals(true, payload["stream"]?.jsonPrimitive?.boolean)
        assertEquals(
            true,
            payload["stream_options"]?.jsonObject?.get("include_usage")?.jsonPrimitive?.boolean,
            "without stream_options.include_usage Gemini streams no usage at all (measured 2026-11-28)",
        )
    }

    @Test
    fun `Gemini's cumulative usage settles the reservation at the final count`() {
        val ledger = SpendLedger(1_000.0)
        var chunks: List<ChatChunk> = emptyList()
        val bodies = withProvider(geminiStream(promptTokens = 590, completionSteps = listOf(16, 40, 86))) { environment, _ ->
            chunks = chat(environment, ledger)
        }

        val sent = sentChars(bodies.single())
        val expected = budget.usdCents(maxOf(ProviderCostBudget.estimatedInputTokens(sent), 590), 86)
        assertEquals(expected, ledger.spentUsdCents(), 1e-9)
        assertTrue(
            ledger.spentUsdCents() < budget.expectedUsdCents(userPromptChars(bodies.single()), LlmChatComposer.DEFAULT_MAX_OUTPUT_TOKENS) / 5,
            "a settled low-reasoning chat should cost a fraction of the unsettled expected charge",
        )
        val done = chunks.last()
        assertTrue(done is ChatChunk.Done, chunks.toString())
        assertEquals(86, done.completionTokens, "the final cumulative count, not an intermediate one")
    }

    @Test
    fun `OpenAI's trailing usage-only chunk settles the reservation`() {
        val ledger = SpendLedger(1_000.0)
        val stream = answer.joinToString("") { sse(delta(it)) } +
            sse("""{"choices":[],"usage":{"prompt_tokens":300,"completion_tokens":120,"total_tokens":420}}""") +
            "data: [DONE]\n\n"
        val bodies = withProvider(stream) { environment, _ -> chat(environment, ledger) }

        val sent = sentChars(bodies.single())
        assertEquals(budget.usdCents(maxOf(ProviderCostBudget.estimatedInputTokens(sent), 300), 120), ledger.spentUsdCents(), 1e-9)
    }

    @Test
    fun `history is priced into the settlement even when the provider reports output only`() {
        // The reservation prices the user prompt alone, so settling on it would never charge for the
        // history the client also sends: up to twelve 500-char turns, more than the prompt itself.
        val history = List(12) { i -> ChatTurn(if (i % 2 == 0) "user" else "assistant", "x".repeat(450)) }
        val ledger = SpendLedger(1_000.0)
        val stream = answer.joinToString("") { sse(delta(it)) } +
            sse("""{"choices":[],"usage":{"completion_tokens":86}}""") + "data: [DONE]\n\n"
        withProvider(stream) { environment, _ -> chat(environment, ledger, request.copy(history = history)) }

        val historyOnly = budget.usdCents(ProviderCostBudget.estimatedInputTokens(history.sumOf { it.content.length }), 86)
        assertTrue(ledger.spentUsdCents() > historyOnly, "spent ${ledger.spentUsdCents()}c, history alone costs ${historyOnly}c")
    }

    @Test
    fun `no usage keeps the expected charge`() {
        val ledger = SpendLedger(1_000.0)
        var chunks: List<ChatChunk> = emptyList()
        val stream = answer.joinToString("") { sse(delta(it)) } + "data: [DONE]\n\n"
        val bodies = withProvider(stream) { environment, _ -> chunks = chat(environment, ledger) }

        assertEquals(
            budget.expectedUsdCents(userPromptChars(bodies.single()), LlmChatComposer.DEFAULT_MAX_OUTPUT_TOKENS),
            ledger.spentUsdCents(),
            1e-9,
        )
        assertTrue(chunks.last() is ChatChunk.Done, chunks.toString())
        assertNull((chunks.last() as ChatChunk.Done).completionTokens)
    }

    @Test
    fun `a stream cut off before DONE keeps the expected charge`() {
        // Gemini's usage is cumulative per chunk, so the last one seen on a broken stream is a
        // partial count for a call the provider may still bill in full.
        val ledger = SpendLedger(1_000.0)
        val cut = geminiStream(promptTokens = 590, completionSteps = listOf(16, 40, 86)).substringBefore("data: [DONE]")
        val bodies = withProvider(cut) { environment, _ -> chat(environment, ledger) }

        assertEquals(
            budget.expectedUsdCents(userPromptChars(bodies.single()), LlmChatComposer.DEFAULT_MAX_OUTPUT_TOKENS),
            ledger.spentUsdCents(),
            1e-9,
        )
    }

    @Test
    fun `a validator veto is still settled and reports its tokens`() {
        val ledger = SpendLedger(1_000.0)
        var chunks: List<ChatChunk> = emptyList()
        val stream = sse(delta("Stockfish thinks this is fine, engine depth 30 [c20].")) +
            sse("""{"choices":[],"usage":{"prompt_tokens":300,"completion_tokens":40}}""") + "data: [DONE]\n\n"
        val bodies = withProvider(stream) { environment, _ -> chunks = chat(environment, ledger) }

        val fallback = chunks.last()
        assertTrue(fallback is ChatChunk.Fallback, chunks.toString())
        assertEquals("validation_rejected", fallback.finishReason)
        assertEquals(40, fallback.completionTokens)
        val sent = sentChars(bodies.single())
        assertEquals(budget.usdCents(maxOf(ProviderCostBudget.estimatedInputTokens(sent), 300), 40), ledger.spentUsdCents(), 1e-9)
    }

    @Test
    fun `the chat diagnostics event carries the billed tokens`() {
        var chunks: List<ChatChunk> = emptyList()
        withProvider(geminiStream(promptTokens = 590, completionSteps = listOf(40, 86))) { environment, _ ->
            val service = PositionChatService(
                ChatServerDependencies(
                    passageRepository = object : PassageRetriever {
                        override fun retrieve(query: String, limit: Int, movesSan: List<String>, eco: String?) =
                            RetrievalResult(passages, "C20")
                    },
                    streamingChatComposer = selectChatComposer(environment, TemplateChatComposer(), SpendLedger(1_000.0)),
                ),
            )
            chunks = runBlocking { service.chat(request).toList() }
        }

        val diagnostics = chunks.filterIsInstance<ChatChunk.Diagnostics>().single().diagnostics
        assertEquals("completed", diagnostics.finishReason)
        assertEquals(86, diagnostics.completionTokens)
    }

    @Test
    fun `settled chats fit many more turns under the daily cap, and the cap still refuses`() {
        val cap = 3.0
        fun turnsBeforeRefusal(stream: String): Pair<Int, ChatChunk> {
            val ledger = SpendLedger(cap)
            var turns = 0
            var last: ChatChunk? = null
            withProvider(stream) { environment, _ ->
                repeat(40) {
                    if (last is ChatChunk.Fallback) return@repeat
                    last = chat(environment, ledger).last()
                    if (last is ChatChunk.Done) turns++
                }
            }
            return turns to assertNotNull(last)
        }

        val (unsettled, unsettledLast) = turnsBeforeRefusal(answer.joinToString("") { sse(delta(it)) } + "data: [DONE]\n\n")
        val (settled, settledLast) = turnsBeforeRefusal(geminiStream(promptTokens = 590, completionSteps = listOf(86)))

        assertEquals(2, unsettled, "a 3c cap admits two chats at the ~1.1c expected charge")
        assertTrue(settled > 4 * unsettled, "settled $settled turns against $unsettled unsettled")
        for (last in listOf(unsettledLast, settledLast)) {
            assertTrue(last is ChatChunk.Fallback, last.toString())
            assertEquals("budget_exhausted", last.finishReason, "an exhausted day must keep its own finishReason")
        }
    }

    private fun chat(
        environment: Map<String, String>,
        ledger: SpendLedger = SpendLedger(1_000.0),
        chatRequest: PositionChatRequest = request,
    ): List<ChatChunk> = runBlocking {
        selectChatComposer(environment, TemplateChatComposer(), ledger).streamCompose(chatRequest, passages).toList()
    }

    /** The Gemini OpenAI-compatible shape, as captured on 2026-11-28: cumulative usage on every chunk. */
    private fun geminiStream(promptTokens: Int = 590, completionSteps: List<Int> = listOf(16, 40, 86)): String {
        val parts = answer.chunked((answer.size + completionSteps.size - 1) / completionSteps.size) { it.joinToString("") }
        val content = parts.zip(completionSteps).joinToString("") { (text, completion) ->
            sse(
                """{"choices":[{"delta":{"content":${Json.encodeToString(text)},"role":"assistant"},"index":0}],""" +
                    """"object":"chat.completion.chunk",${usage(promptTokens, completion)}}""",
            )
        }
        val finish = sse(
            """{"choices":[{"delta":{"extra_content":{"google":{"thought_signature":"Ep8B"}},"role":"assistant"},""" +
                """"finish_reason":"stop","index":0}],"object":"chat.completion.chunk",""" +
                "${usage(promptTokens, completionSteps.last())}}",
        )
        return content + finish + "data: [DONE]\n\n"
    }

    private fun usage(prompt: Int, completion: Int) =
        """"usage":{"completion_tokens":$completion,"prompt_tokens":$prompt,"total_tokens":${prompt + completion}}"""

    private fun delta(text: String) = """{"choices":[{"delta":{"content":${Json.encodeToString(text)}},"index":0}]}"""

    private fun sse(json: String) = "data: $json\n\n"

    private fun messages(body: String) = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray
        .map { it.jsonObject.getValue("content").jsonPrimitive.content }

    /** Every message the provider was sent: what it bills as prompt tokens. */
    private fun sentChars(body: String): Int = messages(body).sumOf(String::length)

    /** The last message, which is the composer's own prompt: what the reservation prices. */
    private fun userPromptChars(body: String): Int = messages(body).last().length

    private fun withProvider(stream: String, block: (Map<String, String>, List<String>) -> Unit): List<String> {
        val bodies = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/chat/completions") { exchange ->
            bodies += exchange.requestBody.bufferedReader().use { it.readText() }
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write(stream.toByteArray()) }
        }
        server.start()
        try {
            block(
                mapOf(
                    "COACH_LLM_API_KEY" to "test-key",
                    "COACH_LLM_API_URL" to "http://127.0.0.1:${server.address.port}/chat/completions",
                    "COACH_LLM_MODEL" to "gemini-3.8-flash",
                    "COACH_LLM_INPUT_USD_PER_MILLION" to "1.5",
                    "COACH_LLM_OUTPUT_USD_PER_MILLION" to "7.5",
                ),
                bodies,
            )
        } finally {
            server.stop(0)
        }
        return bodies
    }
}
