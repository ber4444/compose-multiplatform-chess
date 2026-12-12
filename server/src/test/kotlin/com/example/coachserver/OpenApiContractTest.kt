package com.example.coachserver

import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.SimpleRequest
import com.atlassian.oai.validator.model.SimpleResponse
import com.atlassian.oai.validator.report.MessageResolver
import com.atlassian.oai.validator.schema.SchemaValidator
import com.example.coachapi.ChatTurn
import com.example.coachapi.OpeningExplainRequest
import com.example.coachapi.Passage
import com.example.coachapi.PositionChatRequest
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.swagger.parser.OpenAPIParser
import io.swagger.v3.parser.core.models.ParseOptions
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenApiContractTest {
    private val specUri = Path("openapi.yaml").toAbsolutePath().toUri().toString()
    private val passage = Passage("c20", "King's Pawn Game", "The center is contested by both king pawns.")
    private val retriever = object : PassageRetriever {
        override fun retrieve(
            query: String,
            limit: Int,
            movesSan: List<String>,
            eco: String?,
        ) = RetrievalResult(listOf(passage), eco)
    }

    @Test
    fun `real health and opening responses satisfy openapi`() = testApplication {
        val dependencies = ServerDependencies(passageRepository = retriever, composer = TemplateComposer())
        application { openingCoachModule(dependencies) }
        val validator = OpenApiInteractionValidator.createForSpecificationUrl(specUri).build()

        val healthResponse = client.get("/health")
        val healthReport = validator.validate(
            SimpleRequest.Builder.get("/health").build(),
            SimpleResponse.Builder.ok()
                .withContentType("application/json")
                .withBody(healthResponse.bodyAsText())
                .build(),
        )
        assertFalse(healthReport.hasErrors(), healthReport.messages.toString())

        val request = OpeningExplainRequest("fen", listOf("e4", "e5"), "C20", "en-US")
        val openingResponse = client.post("/v1/openings/explain") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(request))
        }
        val openingReport = validator.validate(
            SimpleRequest.Builder.post("/v1/openings/explain")
                .withContentType("application/json")
                .withBody(Json.encodeToString(request))
                .build(),
            SimpleResponse.Builder.ok()
                .withContentType("application/json")
                .withBody(openingResponse.bodyAsText())
                .build(),
        )
        assertFalse(openingReport.hasErrors(), openingReport.messages.toString())
    }

    @Test
    fun `template chat stream events satisfy openapi`() {
        val events = chatEvents(TemplateChatComposer())
        assertTrue(events.any { it.contains("\"type\":\"token\"") }, events.toString())
        assertTrue(events.last().contains("\"type\":\"done\""), events.toString())
    }

    @Test
    fun `llm chat stream events satisfy openapi`() {
        val composer = StreamingChatComposer { _, _ ->
            flow {
                emit(ChatChunk.Token("The center "))
                emit(ChatChunk.Token("is contested [c20]."))
                emit(ChatChunk.Done("llm-chat-v1", completionTokens = 12))
            }
        }
        val events = chatEvents(composer)
        assertTrue(events.last().contains("llm-chat-v1"), events.toString())
    }

    @Test
    fun `fallback chat stream events satisfy openapi`() {
        val composer = StreamingChatComposer { _, _ ->
            flow {
                emit(ChatChunk.Token("Ungrounded "))
                emit(ChatChunk.Fallback("Both king pawns contest the center [c20]."))
            }
        }
        val events = chatEvents(composer)
        assertTrue(events.last().contains("\"type\":\"fallback\""), events.toString())
    }

    @Test
    fun `error chat stream events satisfy openapi`() {
        val failingRetriever = object : PassageRetriever {
            override fun retrieve(
                query: String,
                limit: Int,
                movesSan: List<String>,
                eco: String?,
            ): RetrievalResult = throw IllegalStateException("index unavailable")
        }
        val events = chatEvents(TemplateChatComposer(), failingRetriever)
        assertEquals(1, events.size, events.toString())
        assertTrue(events.single().contains("\"type\":\"error\""), events.toString())
    }

    @Test
    fun `the event schema rejects payloads the spec does not describe`() {
        val (schemaValidator, eventSchema) = eventSchemaValidator()
        listOf(
            """{"type":"token"}""",
            """{"type":"done","composerId":"unknown-v1"}""",
            """{"type":"bogus"}""",
            """{"type":"token","text":"a","extra":1}""",
        ).forEach { payload ->
            assertTrue(
                schemaValidator.validate(payload, eventSchema, "chatStreamEvent").hasErrors(),
                "expected $payload to be rejected",
            )
        }
    }

    /**
     * Posts one chat turn to the in-process server, checks the request and the `text/event-stream`
     * response against the chat path, then checks every `data:` payload against `ChatStreamEvent`.
     * Returns the payloads in order.
     */
    private fun chatEvents(
        composer: StreamingChatComposer,
        chatRetriever: PassageRetriever = retriever,
    ): List<String> {
        val validator = OpenApiInteractionValidator.createForSpecificationUrl(specUri).build()
        val (schemaValidator, eventSchema) = eventSchemaValidator()
        val request = PositionChatRequest(
            fen = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2",
            movesSan = listOf("e4", "e5"),
            history = listOf(ChatTurn("user", "What opening is this?"), ChatTurn("assistant", "A King's Pawn Game.")),
            userMessage = "What is the plan here?",
        )
        val requestJson = Json.encodeToString(request)
        var body = ""
        var status = HttpStatusCode.OK
        var contentType = ""
        testApplication {
            application {
                openingCoachModule(
                    dependencies = ServerDependencies(passageRepository = retriever, composer = TemplateComposer()),
                    chatService = PositionChatService(ChatServerDependencies(chatRetriever, composer)),
                )
            }
            val response = client.postChat(requestJson)
            status = response.status
            contentType = response.headers["Content-Type"].orEmpty()
            body = response.bodyAsText()
        }
        assertEquals(HttpStatusCode.OK, status, body)
        assertTrue(contentType.startsWith("text/event-stream"), contentType)

        val interaction = validator.validate(
            SimpleRequest.Builder.post("/v1/positions/chat/stream")
                .withContentType("application/json")
                .withBody(requestJson)
                .build(),
            SimpleResponse.Builder.ok()
                .withContentType("text/event-stream")
                .withBody(body)
                .build(),
        )
        assertFalse(interaction.hasErrors(), interaction.messages.toString())

        val payloads = body.split("\n\n")
            .filter { it.startsWith("data: ") }
            .map { it.removePrefix("data: ") }
        assertTrue(payloads.isNotEmpty(), body)
        payloads.forEach { payload ->
            val report = schemaValidator.validate(payload, eventSchema, "chatStreamEvent")
            assertFalse(report.hasErrors(), "$payload: ${report.messages}")
        }
        return payloads
    }

    private suspend fun HttpClient.postChat(requestJson: String) = post("/v1/positions/chat/stream") {
        contentType(ContentType.Application.Json)
        setBody(requestJson)
    }

    private fun eventSchemaValidator(): Pair<SchemaValidator, io.swagger.v3.oas.models.media.Schema<*>> {
        val parsed = OpenAPIParser().readLocation(specUri, null, ParseOptions().apply { isResolve = true })
        assertTrue(parsed.messages.isNullOrEmpty(), parsed.messages.toString())
        val openApi = parsed.openAPI
        val eventSchema = openApi.components.schemas.getValue("ChatStreamEvent")
        return SchemaValidator(openApi, MessageResolver()) to eventSchema
    }
}
