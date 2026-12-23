package com.example.ondeviceai

import co.touchlab.kermit.Logger
import com.example.ondeviceai.AiAvailability
import com.example.ondeviceai.RulePassage
import com.example.ondeviceai.RulesQaGrounding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

import com.example.ondeviceai.AiRoutePolicies

/**
 * Android rules Q&A: BM25 finds the passages for the user's question, and one model turn phrases a cited
 * answer from them. The model never chooses what is looked up.
 *
 * A turn before it used to ask the model for a second query. It took about half of the total time and
 * did not improve the answers (`docs/benchmarks/on-device-ai/rules-qa-decisions-2026-12.md`).
 */
class OnDeviceRulesQaAnswerer(
    private val executor: AiRouteExecutor,
    private val lookupTool: RuleLookupTool,
) : RulesQaAnswerer {

    private val logger = Logger.withTag("RulesQa")

    override suspend fun answer(question: String, route: VendorRoute): RulesQaModelOutput =
        answer(question, route, null)

    /** Reports the model turn before the passage can replace it. */
    suspend fun answer(
        question: String,
        route: VendorRoute,
        record: ((RulesQaModelOutput?, String?) -> Unit)?,
    ): RulesQaModelOutput {
        fun fallback(passages: List<RulePassage>, reason: String): RulesQaModelOutput {
            record?.invoke(null, reason)
            return grounded(passages)
        }

        // Retrieval runs FIRST, on the user's own question, and is never gated on the model.
        //
        // It used to be: the model had to emit a parseable `lookup_rule` envelope before any lookup
        // happened at all, so a 270M model fumbling its JSON meant a corpus that contains the answer
        // was never even searched. The question is itself a good BM25 query -- "Game is a draw when
        // only kings remain?" scores `draw-dead-position` first by a wide margin -- so the model was
        // a single point of failure in front of a step that already worked without it.
        val passages = lookupTool.lookup(question).take(ANSWER_PASSAGES)
        if (passages.isEmpty()) return fallback(passages, "no passage was retrieved")

        val generator = executor.execute(route) ?: return fallback(passages, "no local model")
        return try {
            val status = generator.status()
            if (status !is AiAvailability.Available) return fallback(passages, "model availability: $status")

            val passageText = passages.joinToString("\n") { passage ->
                "[${passage.id}] ${passage.title}: ${passage.text}"
            }
            val answer = withTimeoutOrNull(AiRoutePolicies.rulesQaOffline.latencyBudget.completeMs.milliseconds) {
                generator.runTurn(
                    AiGenerationRequest(
                        systemPrompt = ANSWER_SYSTEM_PROMPT,
                        userPrompt = """
                            Question: $question

                            Retrieved offline rules:
                            $passageText

                            Reply with one or two sentences that answer the question directly, then the
                            id of the rule you used in square brackets. Do not list the rules and do not
                            copy them word for word. State only what the rule you cite says. If none of
                            these rules answers the question, say that the offline rules do not cover it.

                            Example of the shape: <your answer> [${passages.first().id}]
                        """.trimIndent(),
                        // The example's id is deliberately a *retrieved* one: a model that copies the
                        // example verbatim still produces a citation the validator accepts, instead of
                        // inventing `[rule-id]` and failing closed to the passage text.
                        //
                        // Its *body* carries no content on purpose. It used to read "Yes -- with no way
                        // left to force mate the game is drawn", and Gemini Nano copied that "Yes" and
                        // the dead-position claim into unrelated draw answers ("Yes, players must
                        // agree to a draw if there is no possible mate").
                        maxOutputTokens = 160,
                        temperature = 0.2,
                    ),
                )
            } ?: return fallback(passages, "answer generation timed out")

            val rejection = RulesQaGrounding.rejectionReason(answer, passages)
            val ids = passages.map { it.id }
            record?.invoke(RulesQaModelOutput(answer, ids, passages), rejection)
            rejection?.let { reason ->
                logger.i { "model wording refused ($reason); answering from the passage instead" }
            }
            RulesQaModelOutput(
                // Uncited or over-long model prose falls back to the passage text, not to
                // RulesQaFallback -- see RulesQaGrounding. Retrieval succeeded; the user gets the rule.
                text = RulesQaGrounding.answerOrReference(answer, passages),
                retrievedPassageIds = ids,
                retrievedPassages = passages,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (failure: Throwable) {
            // A native generation failure must not discard a retrieval that already succeeded.
            fallback(passages, "generation error: ${failure.message}")
        } finally {
            try {
                generator.release()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Closing a failed native generator must not replace the deterministic fallback.
            }
        }
    }

    private suspend fun OnDeviceTextGenerator.runTurn(request: AiGenerationRequest): String {
        val text = StringBuilder()
        var sawToken = false
        generate(request).collect { output ->
            when (output) {
                is AiTokenOrFinal.Token -> {
                    sawToken = true
                    text.append(output.text)
                }
                // `Final` repeats the streamed text; see DefaultAiCoachOrchestrator.
                is AiTokenOrFinal.Final -> if (!sawToken) text.append(output.text)
                is AiTokenOrFinal.ToolCall -> {}
            }
        }
        return text.toString().trim()
    }

    private fun ungrounded(text: String) = RulesQaModelOutput(
        text = text,
        retrievedPassageIds = emptyList(),
        retrievedPassages = emptyList(),
    )

    /**
     * Retrieval succeeded but the model never contributed (absent, unavailable, or it threw).
     * Empty passages collapse to [ungrounded], which is the one case that should reach
     * `RulesQaFallback`: nothing was found, so there is genuinely nothing to report.
     */
    private fun grounded(passages: List<RulePassage>) = RulesQaModelOutput(
        text = RulesQaGrounding.composeFromPassages(passages),
        retrievedPassageIds = passages.map { it.id },
        retrievedPassages = passages,
    )

    private companion object {
        /**
         * How many retrieved passages reach the answer prompt.
         *
         * This was 2, sized for gemma3-270m via Cactus (which echoed four passages back instead of
         * answering). That model is gone; Gemini Nano on a Pixel 10 Pro XL answers from four without
         * echoing, and BM25's top four hold the right rule for 32 of 34 benchmark questions against
         * 28 for its top two. With 2, the correct rule sat at rank 3–4 for every factually wrong in-corpus
         * answer in the November 2026 benchmark. Re-measure before lowering it again.
         */
        const val ANSWER_PASSAGES = 4

        const val ANSWER_SYSTEM_PROMPT = """
            You answer chess-rules questions only from retrieved offline passages. Answer the
            question in your own words -- never reproduce the passages as a list. Be concise,
            never invent a rule, and cite an exact passage id in square brackets.
        """
    }
}
