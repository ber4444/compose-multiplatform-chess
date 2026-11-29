package com.example.coachserver

import com.example.coachapi.OpeningExplainRequest
import com.example.coachapi.Passage
import com.example.coachapi.PositionChatRequest
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderReasoningEffortTest {
    private val text = "Both king pawns contest the center and open development lines [c20]. " +
        "Central control supports early piece development toward key squares [c20]."
    private val passages = listOf(Passage("c20", "King's Pawn Game", text.replace(" [c20]", "")))
    private val fen = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2"

    @Test
    fun `opening composer forwards configured reasoning effort and omits it by default`() {
        for (effort in listOf(null, "low")) withProvider(effort) { environment, bodies ->
            val result = selectComposer(environment, TemplateComposer()).compose(
                OpeningExplainRequest(fen, listOf("e4", "e5"), "C20"), passages,
            )
            assertEquals(LlmComposer.ID, result.composerId)
            assertEffort(bodies.single(), effort)
        }
    }

    @Test
    fun `chat composer forwards configured reasoning effort and omits it by default`() {
        for (effort in listOf(null, "low")) withProvider(effort) { environment, bodies ->
            val chunks = runBlocking {
                selectChatComposer(environment, TemplateChatComposer()).streamCompose(
                    PositionChatRequest(fen, listOf("e4", "e5"), "C20", userMessage = "Why develop pieces?"), passages,
                ).toList()
            }
            assertTrue(chunks.last() is ChatChunk.Done, chunks.toString())
            assertEffort(bodies.single(), effort)
            assertEquals("true", Json.parseToJsonElement(bodies.single()).jsonObject["stream"]?.jsonPrimitive?.content)
        }
    }

    private fun assertEffort(body: String, effort: String?) {
        val payload = Json.parseToJsonElement(body).jsonObject
        if (effort == null) assertFalse("reasoning_effort" in payload)
        else assertEquals(effort, payload["reasoning_effort"]?.jsonPrimitive?.content)
    }

    private fun withProvider(effort: String?, block: (Map<String, String>, List<String>) -> Unit) {
        val bodies = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/chat/completions") { exchange ->
            bodies += exchange.requestBody.bufferedReader().use { it.readText() }
            val content = Json.encodeToString(text)
            val bytes = """{"choices":[{"message":{"content":$content}}],"usage":{"completion_tokens":100}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val environment = mapOf(
                "COACH_LLM_API_KEY" to "test-key",
                "COACH_LLM_API_URL" to "http://127.0.0.1:${server.address.port}/chat/completions",
                "COACH_LLM_MODEL" to "gemini-3.8-flash",
                "COACH_LLM_INPUT_USD_PER_MILLION" to "1.5",
                "COACH_LLM_OUTPUT_USD_PER_MILLION" to "7.5",
            ) + (effort?.let { mapOf("COACH_LLM_REASONING_EFFORT" to it) } ?: emptyMap())
            block(environment, bodies)
        } finally {
            server.stop(0)
        }
    }
}
