package com.example.coachserver

import com.example.coachapi.OpeningExplainRequest
import com.example.coachapi.Passage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The opening route's settle-up, through the real [OpenAiCompatibleLlmClient] and the real
 * validator.
 *
 * The route used to settle its [SpendLedger] reservation with the user prompt's length alone. That
 * left out the system prompt it also sends, and ignored the `prompt_tokens` the provider reports,
 * even though chess passages tokenize denser than three characters per token. Settling below the
 * bill lets the daily cap overspend. The chat route had the same gap and was fixed first;
 * [ProviderCostBudget.settledUsdCents] is now the one rule both routes settle with.
 *
 * Every expected charge is computed from the request body the transport actually received, so
 * these tests depend on what was sent, not on the private prompt constants.
 */
class OpeningUsageSettlementTest {

    private val budget = ProviderCostBudget(
        maxUsdCents = 1.5,
        inputUsdPerMillionTokens = 1.50,
        outputUsdPerMillionTokens = 7.50,
    )

    private class Sent(val systemChars: Int, val userChars: Int) {
        val totalChars get() = systemChars + userChars
    }

    private fun compose(usage: String?): Triple<ComposedText, Sent, SpendLedger> {
        val ledger = SpendLedger(maxUsdCentsPerWindow = 100.0, nowMillis = { 1_000_000L })
        var sent: Sent? = null
        val composer = LlmComposer(
            client = OpenAiCompatibleLlmClient.forTesting(
                transport = { body ->
                    val messages = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray
                    fun lengthOf(role: String) = messages.map { it.jsonObject }
                        .single { it.getValue("role").jsonPrimitive.content == role }
                        .getValue("content").jsonPrimitive.content.length
                    sent = Sent(systemChars = lengthOf("system"), userChars = lengthOf("user"))
                    answer(usage)
                },
            ),
            fallback = TemplateComposer(),
            budget = budget,
            ledger = ledger,
        )
        val result = composer.compose(request, passages)
        return Triple(result, checkNotNull(sent) { "the provider was never called" }, ledger)
    }

    @Test
    fun `input is settled over the system prompt and the user prompt, not the user prompt alone`() {
        val (result, sent, ledger) = compose("""{"completion_tokens":100}""")

        assertEquals(LlmComposer.ID, result.composerId, "the call must be accepted for the settle-up to be the one under test")
        assertTrue(sent.systemChars > 0)
        assertEquals(
            budget.usdCents(ProviderCostBudget.estimatedInputTokens(sent.totalChars), 100),
            ledger.spentUsdCents(),
            1e-9,
        )
        assertTrue(
            ledger.spentUsdCents() > budget.estimateUsdCents(sent.userChars, 100),
            "the old user-prompt-only price is below what was sent",
        )
    }

    @Test
    fun `a reported prompt count above the estimate is what gets charged`() {
        val (_, sent, ledger) = compose("""{"prompt_tokens":5000,"completion_tokens":100,"total_tokens":5100}""")

        assertTrue(ProviderCostBudget.estimatedInputTokens(sent.totalChars) < 5000, "the case needs the report to win")
        assertEquals(budget.usdCents(5000, 100), ledger.spentUsdCents(), 1e-9)
    }

    @Test
    fun `a reported prompt count below the estimate does not lower the charge`() {
        val (_, sent, ledger) = compose("""{"prompt_tokens":1,"completion_tokens":100,"total_tokens":101}""")

        assertEquals(
            budget.usdCents(ProviderCostBudget.estimatedInputTokens(sent.totalChars), 100),
            ledger.spentUsdCents(),
            1e-9,
        )
    }

    @Test
    fun `with no usage the reservation stands at the expected cost`() {
        val (result, sent, ledger) = compose(usage = null)

        assertEquals(LlmComposer.ID, result.composerId)
        assertEquals(
            budget.expectedUsdCents(sent.userChars, LlmComposer.DEFAULT_MAX_OUTPUT_TOKENS),
            ledger.spentUsdCents(),
            1e-9,
        )
    }

    private fun answer(usage: String?): String =
        """{"choices":[{"message":{"role":"assistant","content":""" +
            """"Black fights for the center asymmetrically with counterplay [lichess-b-373-b20]. """ +
            """White offers rapid development and open lines toward the center [lichess-b-374-b21]."}}]""" +
            (usage?.let { ""","usage":$it""" } ?: "") + "}"

    private val passages = listOf(
        Passage("lichess-b-373-b20", "Sicilian Defense", "Black answers 1.e4 with 1...c5, fighting for the center."),
        Passage("lichess-b-374-b21", "Smith-Morra Gambit", "White offers a pawn for rapid development and open lines."),
    )

    private val request = OpeningExplainRequest(
        fen = "rnbqkbnr/pp1ppppp/8/2p5/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2",
        movesSan = listOf("e4", "c5", "Nf3", "d6"),
        eco = "B90",
        locale = "en-US",
    )
}
