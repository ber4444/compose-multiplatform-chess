package com.example.coachserver

import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.SimpleRequest
import com.atlassian.oai.validator.model.SimpleResponse
import com.example.coachapi.MoveCoachTelemetryReport
import com.example.coachapi.Passage
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoveCoachTelemetryTest {
    private val specUri = Path("openapi.yaml").toAbsolutePath().toUri().toString()
    private val retriever = object : PassageRetriever {
        override fun retrieve(query: String, limit: Int, movesSan: List<String>, eco: String?) =
            RetrievalResult(listOf(Passage("c20", "King's Pawn Game", "The center is contested.")), eco)
    }
    private val dependencies = ServerDependencies(passageRepository = retriever, composer = TemplateComposer())

    private fun move(
        outcome: String = "shown",
        waitMs: Long? = 900,
        firstOfLaunch: Boolean = false,
        fallbackReason: String? = null,
        deviceModel: String = "iPhone17,1",
    ) = MoveCoachTelemetryReport(
        event = MoveCoachTelemetryReport.EVENT_MOVE,
        platform = "ios",
        appVersion = "1.4 (57)",
        osVersion = "26.2",
        deviceModel = deviceModel,
        distribution = "testflight",
        route = "apple-foundation-models",
        outcome = outcome,
        fallbackReason = fallbackReason,
        waitMs = waitMs,
        modelFirstTokenMs = waitMs?.let { it - 100 },
        modelCompleteMs = waitMs?.let { it - 50 },
        firstOfLaunch = firstOfLaunch,
        routeMs = 4,
        tokenCount = 18,
        answerChars = 96,
        rejectedRule = if (fallbackReason == "validation") "echoed-prompt" else null,
        steps = listOf("route-start", "route-decided", "generate-start", "first-token", "generate-complete") +
            if (outcome == "fallback") listOf("validation-rejected", "fallback") else emptyList(),
    )

    @Test
    fun `an accepted report is logged once, counted, and both directions satisfy openapi`() = testApplication {
        val logged = mutableListOf<String>()
        application { openingCoachModule(dependencies, telemetryLog = { logged += it }) }
        val validator = OpenApiInteractionValidator.createForSpecificationUrl(specUri).build()
        val body = Json.encodeToString(move())

        val posted = client.post("/v1/telemetry/move-coach") {
            contentType(ContentType.Application.Json)
            header("Fly-Client-IP", "203.0.113.9")
            setBody(body)
        }
        assertEquals(HttpStatusCode.NoContent, posted.status)
        val postReport = validator.validate(
            SimpleRequest.Builder.post("/v1/telemetry/move-coach").withContentType("application/json").withBody(body).build(),
            SimpleResponse.Builder.noContent().build(),
        )
        assertFalse(postReport.hasErrors(), postReport.messages.toString())

        assertEquals(1, logged.size)
        assertTrue(logged.single().startsWith("move-coach-telemetry {"), logged.single())
        assertFalse("203.0.113.9" in logged.single(), "the caller's IP must never reach the log")

        val summaryText = client.get("/v1/telemetry/move-coach").bodyAsText()
        val summaryReport = validator.validate(
            SimpleRequest.Builder.get("/v1/telemetry/move-coach").build(),
            SimpleResponse.Builder.ok().withContentType("application/json").withBody(summaryText).build(),
        )
        assertFalse(summaryReport.hasErrors(), summaryReport.messages.toString())
        val summary = Json.decodeFromString<MoveCoachTelemetrySummary>(summaryText)
        assertEquals(1, summary.reports)
        assertEquals(mapOf("shown" to 1L), summary.moveOutcomes)
        assertEquals(900, summary.shownWaitMs?.p50)
        assertEquals(mapOf("iPhone17,1" to 1L), summary.devices)
    }

    @Test
    fun `an empty summary satisfies openapi`() = testApplication {
        application { openingCoachModule(dependencies) }
        val validator = OpenApiInteractionValidator.createForSpecificationUrl(specUri).build()
        val text = client.get("/v1/telemetry/move-coach").bodyAsText()
        val report = validator.validate(
            SimpleRequest.Builder.get("/v1/telemetry/move-coach").build(),
            SimpleResponse.Builder.ok().withContentType("application/json").withBody(text).build(),
        )
        assertFalse(report.hasErrors(), report.messages.toString())
        assertNull(Json.decodeFromString<MoveCoachTelemetrySummary>(text).shownWaitMs)
    }

    @Test
    fun `a report that could forge a log line is refused and nothing is logged`() = testApplication {
        val logged = mutableListOf<String>()
        application { openingCoachModule(dependencies, telemetryLog = { logged += it }) }
        val forged = move(deviceModel = "iPhone\nopening-provider-failed fake")
        val response = client.post("/v1/telemetry/move-coach") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(forged))
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue("deviceModel" in response.bodyAsText())
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `an outcome from the wrong event is refused`() {
        assertEquals("outcome", MoveCoachTelemetryRules.violation(move(outcome = "model-available")))
        assertEquals("ms", MoveCoachTelemetryRules.violation(move(waitMs = -1)))
        assertEquals("fallbackReason", MoveCoachTelemetryRules.violation(move(fallbackReason = "Generation error: boom")))
        assertNull(MoveCoachTelemetryRules.violation(move(outcome = "fallback", fallbackReason = "other:generation-error")))
    }

    @Test
    fun `reports from a newer app with extra fields still count`() = testApplication {
        application { openingCoachModule(dependencies, telemetryLog = {}) }
        val withExtra = Json.encodeToString(move()).removeSuffix("}") + ",\"batteryPercent\":80}"
        val response = client.post("/v1/telemetry/move-coach") {
            contentType(ContentType.Application.Json)
            setBody(withExtra)
        }
        assertEquals(HttpStatusCode.NoContent, response.status)
    }

    @Test
    fun `telemetry has its own rate limit and cannot use up the chat allowance`() = testApplication {
        application {
            openingCoachModule(
                dependencies,
                rateLimiter = { true },
                telemetryRateLimiter = { false },
                telemetryLog = {},
            )
        }
        val telemetry = client.post("/v1/telemetry/move-coach") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(move()))
        }
        assertEquals(HttpStatusCode.TooManyRequests, telemetry.status)
        val opening = client.post("/v1/openings/explain") {
            contentType(ContentType.Application.Json)
            setBody("""{"fen":"fen","movesSan":["e4"]}""")
        }
        assertEquals(HttpStatusCode.OK, opening.status)
    }

    @Test
    fun `the summary keeps each launch's cold request apart and uses nearest-rank percentiles`() {
        val store = MoveCoachTelemetryStore(now = { Instant.parse("2026-12-12T00:00:00Z") })
        listOf(100L, 200L, 300L, 400L, 1_000L).forEach { store.record(move(waitMs = it)) }
        store.record(move(waitMs = 4_600, firstOfLaunch = true))
        store.record(move(outcome = "fallback", fallbackReason = "validation", waitMs = 950))
        store.record(move(outcome = "cancelled", waitMs = 300))

        val summary = store.summary()
        assertEquals(300, summary.shownWaitMs?.p50)
        assertEquals(1_000, summary.shownWaitMs?.p90)
        assertEquals(5, summary.shownWaitMs?.count)
        assertEquals(4_600, summary.shownWaitMsFirstOfLaunch?.p50)
        assertEquals(8, summary.allMovesWaitMs?.count)
        assertEquals(mapOf("shown" to 6L, "fallback" to 1L, "cancelled" to 1L), summary.moveOutcomes)
        assertEquals(mapOf("validation" to 1L), summary.fallbackReasons)
        assertEquals(mapOf("echoed-prompt" to 1L), summary.rejectedRules)
        assertEquals(
            7L,
            summary.flows["route-start>route-decided>generate-start>first-token>generate-complete"],
        )
    }

    @Test
    fun `steps outside the app's vocabulary are refused`() {
        assertEquals("steps", MoveCoachTelemetryRules.violation(move().copy(steps = listOf("route-start", "said: hello"))))
        assertEquals("rejectedRule", MoveCoachTelemetryRules.violation(move().copy(rejectedRule = "Named a piece: bishop")))
        assertEquals("count", MoveCoachTelemetryRules.violation(move().copy(answerChars = -1)))
    }

    @Test
    fun `junk keys past the cap fold into one bucket`() {
        val store = MoveCoachTelemetryStore(maxKeysPerTally = 2)
        listOf("iPhone1,1", "iPhone2,1", "iPhone3,1", "iPhone4,1").forEach { store.record(move(deviceModel = it)) }
        assertEquals(mapOf("iPhone1,1" to 1L, "iPhone2,1" to 1L, "(other)" to 2L), store.summary().devices)
    }
}
