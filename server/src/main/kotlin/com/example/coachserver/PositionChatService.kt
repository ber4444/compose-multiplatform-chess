package com.example.coachserver

import com.example.coachapi.ChatStreamEvent
import com.example.coachapi.ChatTurn
import com.example.coachapi.Passage
import com.example.coachapi.PositionChatRequest
import com.example.coachapi.CloudDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * One unit of the streamed position-chat response.
 *
 * - [Token] carries a fragment of assistant text to append to the UI.
 * - [Fallback] signals that the accumulated stream failed validation (or the provider errored) and
 *   the deterministic [TemplateChatComposer] text should be shown instead. Streamed tokens already
 *   shown should be replaced by the fallback text — it is never persisted unvalidated into history.
 * - [Done] terminates the stream on a *validated* turn; [composerId] marks whether the turn was
 *   produced by the LLM (`llm-chat-v1`) or the template (`template-chat-v1`).
 */
sealed interface ChatChunk {
    data class Token(val text: String) : ChatChunk
    data class Fallback(
        val text: String,
        val finishReason: String = "fallback",
        val completionTokens: Int? = null,
        val rawProviderOutput: String? = null
    ) : ChatChunk
    data class Done(
        val composerId: String,
        val completionTokens: Int? = null,
        val rawProviderOutput: String? = null
    ) : ChatChunk
    data class Diagnostics(val diagnostics: CloudDiagnostics) : ChatChunk
    data class Error(val message: String?) : ChatChunk
}

/** Maps an internal [ChatChunk] to the shared [ChatStreamEvent] wire model. */
fun ChatChunk.toEvent(): ChatStreamEvent = when (this) {
    is ChatChunk.Token -> ChatStreamEvent(type = ChatStreamEvent.TYPE_TOKEN, text = text)
    is ChatChunk.Fallback -> ChatStreamEvent(
        type = ChatStreamEvent.TYPE_FALLBACK,
        text = text,
        composerId = TemplateChatComposer.ID,
    )
    is ChatChunk.Done -> ChatStreamEvent(type = ChatStreamEvent.TYPE_DONE, composerId = composerId)
    is ChatChunk.Diagnostics -> ChatStreamEvent(type = ChatStreamEvent.TYPE_DIAGNOSTICS, diagnostics = diagnostics)
    is ChatChunk.Error -> ChatStreamEvent(type = ChatStreamEvent.TYPE_ERROR, text = message)
}

/**
 * Streaming composer for position chat. Composes a grounded reply to [request] and streams it.
 *
 * Contract: implementations MUST validate the *accumulated* text with [PositionChatValidator] at
 * stream end; on failure they emit a single [ChatChunk.Fallback] carrying deterministic text and
 * never emit [ChatChunk.Done] with the unvalidated composer id.
 */
fun interface StreamingChatComposer {
    fun streamCompose(request: PositionChatRequest, passages: List<Passage>): Flow<ChatChunk>
}

/**
 * Deterministic, network-free composer — the fallback for the LLM composer and the default when no
 * provider key is configured. Emits a short grounded paragraph citing the top passage, capped to
 * [PositionChatValidator.MAX_OUTPUT_CHARS].
 */
class TemplateChatComposer : StreamingChatComposer {
    override fun streamCompose(request: PositionChatRequest, passages: List<Passage>): Flow<ChatChunk> = flow {
        val text = buildText(request, passages)
        // Pace the deterministic text into a few chunks so the streaming UX is exercised the same
        // way as the LLM path in tests/evals; on a real provider these arrive token-by-token.
        text.splitIntoChunks().forEach { emit(ChatChunk.Token(it)) }
        emit(ChatChunk.Done(ID))
    }

    private fun buildText(request: PositionChatRequest, passages: List<Passage>): String {
        val moveLine = request.movesSan.takeLast(4).joinToString(" ").ifBlank { "this position" }
        val grounded = when {
            passages.isEmpty() -> "After $moveLine, focus on central control, piece development, and king safety."
            else -> sentence(passages.first().text)
        }
        // The base corpus is still mostly opening identification, not authored plan cards. Saying
        // so directly is more useful and more honest than presenting a label as an answer to
        // "What is the plan?"; the sourced sentence remains available as context.
        val answer = if (passages.isNotEmpty() && isPlanQuestion(request.userMessage)) {
            "The retrieved material does not specify a plan. $grounded"
        } else {
            grounded
        }
        return answer.truncateAtWord(PositionChatValidator.MAX_OUTPUT_CHARS)
    }

    private fun isPlanQuestion(question: String): Boolean = PLAN_QUESTION.containsMatchIn(question)

    private fun sentence(text: String): String {
        val compact = text.replace(Regex("\\s+"), " ").trim()
        val first = compact.substringBefore('.').trim().truncateAtWord(125)
        return if (first.endsWith('\u2026') || first.lastOrNull() in setOf('!', '?', '.')) first else "$first."
    }

    companion object {
        const val ID = "template-chat-v1"
        private val PLAN_QUESTION = Regex("\\b(plan|play next|what should|how should)\\b", RegexOption.IGNORE_CASE)
    }
}

/**
 * Truncates to [limit] on a word boundary. `take(limit)` shipped `"…Italian G"` and
 * `"…French Defense is c"` to users in the 2026-08-05 sample: the fallback is the text shown when
 * the model path fails, so a mid-word cut is the *only* thing some users ever read.
 */
internal fun String.truncateAtWord(limit: Int): String {
    val trimmed = trim()
    if (trimmed.length <= limit) return trimmed
    // Leave room for the ellipsis so we never exceed `limit`
    val cutLimit = limit - 1
    if (cutLimit <= 0) return "\u2026"
    val cut = trimmed.take(cutLimit)
    val boundary = cut.lastIndexOfAny(charArrayOf(' ', '\t', '\n'))
    // Fall back to a hard cut if there's no boundary in the second half of the string to avoid losing too much text
    return if (boundary <= cutLimit / 2) "$cut\u2026" else (cut.take(boundary).trimEnd(',', ';', ':', ' ') + "\u2026").trim()
}

/**
 * Holds back a *leading* run of note-shaped lines so scratchpad never reaches the client mid-stream.
 *
 * [ModelOutputCleaner] can only judge a complete line, so output is withheld until the stream has
 * produced a line break or a sentence end; at that point the accumulated text is cleaned and
 * released, and the gate becomes a pass-through. In practice the provider returns whole completions
 * (see the plan's P1-2), so this resolves on the first chunk.
 *
 * Deliberately only *leading* notes, matching ModelOutputCleaner's own rule: removing a note from
 * the middle of an answer would be editing the answer.
 */
internal class LeadingNoteGate {
    private var released = false
    private val pending = StringBuilder()

    fun push(text: String): String {
        if (released) return text
        if (text.isEmpty()) return ""
        pending.append(text)
        val whole = pending.toString()
        val lines = whole.split('\n')
        val firstProse = lines.indexOfFirst { it.isNotBlank() && !ModelOutputCleaner.isNoteLine(it) }
        if (firstProse == -1) {
            // Everything so far is note-shaped. Keep only the incomplete trailing line: the
            // complete ones are decided, and holding them would grow without bound on a model that
            // deliberates at length.
            val lastBreak = whole.lastIndexOf('\n')
            if (lastBreak >= 0) {
                pending.setLength(0)
                pending.append(whole.substring(lastBreak + 1))
            }
            return ""
        }
        // Release from the first prose line **verbatim** — no trim. Trimming here would silently
        // eat the spaces between deltas and re-glue the answer as "…center.King safety…".
        released = true
        pending.setLength(0)
        return lines.drop(firstProse).joinToString("\n")
    }

    /** Whatever is still held when the stream ends without ever producing a prose line. */
    fun flush(): String {
        if (released) return ""
        released = true
        val remainder = pending.toString()
        pending.setLength(0)
        // All notes and nothing else: hand it back rather than returning "", so the turn fails
        // validation as invalid output instead of silently becoming empty. Same rule as
        // ModelOutputCleaner.dropLeadingNotes.
        return remainder
    }
}

private fun String.splitIntoChunks(): List<String> {
    if (isEmpty()) return emptyList()
    // Preserve every separator at the chunk boundary. Splitting on spaces and putting them back into
    // a new chunk used to turn "Black answers" into "Blackanswers" in the UI.
    val words = Regex("\\S+\\s*").findAll(this).map { it.value }.toList()
    val chunks = mutableListOf<String>()
    val current = StringBuilder()
    for (word in words) {
        if (current.isNotEmpty() && current.length + word.length > 24) {
            chunks.add(current.toString())
            current.setLength(0)
        }
        current.append(word)
    }
    if (current.isNotEmpty()) chunks.add(current.toString())
    return chunks
}

/**
 * Streaming LLM composer for position chat. Builds a grounded prompt, streams the OpenAI-compatible
 * provider response token-by-token, and validates the accumulated text at stream end — emitting a
 * [ChatChunk.Fallback] on validation failure or provider error. The grounding passages are pinned
 * into the prompt on every turn so multi-turn conversation cannot drift off the position.
 */
class LlmChatComposer(
    private val client: StreamingLlmClient,
    private val fallback: TemplateChatComposer = TemplateChatComposer(),
    private val budget: ProviderCostBudget = ProviderCostBudget(0.2, 0.0, 0.0),
    // Must cover reasoning tokens, not just the visible answer. Thinking models (the configured
    // gemini-3.5-flash is one) spend most of the budget before emitting any content: at 160 the
    // stream ended with finish_reason=length on a truncated, uncited fragment, which the
    // validator then rejected — surfacing as a fallback bubble with no visible cause. Overridable
    // via COACH_LLM_CHAT_MAX_OUTPUT_TOKENS (see [selectChatComposer]) for other providers/models.
    private val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    /**
     * The same process-wide [SpendLedger] the opening route reserves against — one cap over both
     * surfaces, since one provider bill covers both. Defaults to no ceiling so a test composer
     * behaves as it always did; production wires it through [selectChatComposer].
     */
    private val ledger: SpendLedger = SpendLedger.unlimited(),
) : StreamingChatComposer {
    override fun streamCompose(request: PositionChatRequest, passages: List<Passage>): Flow<ChatChunk> = flow {
        val prompt = userPrompt(request, passages)
        if (prompt.length > MAX_PROVIDER_INPUT_CHARS || !budget.admits(prompt.length, maxOutputTokens)) {
            fallback.streamCompose(request, passages).collect { emit(it) }
            return@flow
        }
        // Reserved at the expected cost before the call and settled against reported usage after
        // it, as LlmComposer does. A turn whose usage never arrives (a provider that ignores
        // stream_options, a stream cut short, a client disconnect) keeps the expected charge: the
        // cap overcharges rather than undercharges.
        val reservation = when (val outcome = ledger.tryReserve(budget.expectedUsdCents(prompt.length, maxOutputTokens))) {
            is SpendOutcome.Refused -> {
                // Same reason the two downgrades beside it are logged: from the client's side an
                // exhausted daily cap and a deliberately deterministic deployment are the same bubble.
                if (outcome.loggable) {
                    println(
                        "chat-provider-skipped ledger: spent ${"%.2f".format(outcome.spentUsdCents)}c of " +
                            "${"%.2f".format(outcome.capUsdCents)}c today, ${outcome.refusalsInWindow} refused so far",
                    )
                }
                emit(ChatChunk.Fallback(fallbackText(request, passages), finishReason = "budget_exhausted"))
                return@flow
            }
            is SpendOutcome.Reserved -> outcome.reservation
        }
        var usage: LlmStreamEvent.Usage? = null
        // Called on exactly one exit path below: Reservation.settle applies its delta each time.
        fun settle() {
            usage?.let { reservation.settle(settledUsdCents(request, prompt, it)) }
        }
        val accumulated = StringBuilder()
        var insideThink = false
        var buffer = StringBuilder()
        // Stripping the fence only from the copy handed to the validator fixes the rejection but
        // still streams ```json to the user. Both the emitted tokens and the validated text go
        // through this, so what the judge sees and what the validator sees are the same string.
        val fence = CodeFenceStripper()
        // Deliberation that is not `<think>`-tagged. Observed on the deployment 2026-08-05: the
        // model wrote "* Let's make sure the ID is exactly ``." above its answer, the fence stripper
        // had nothing to catch, and PositionChatValidator accepted the result — so scratchpad
        // reached the user and terminated with `done`. ModelOutputCleaner already handled this shape
        // for the one-shot route; the chat route never used it.
        val notes = LeadingNoteGate()

        try {
            client.streamGenerate(SYSTEM_PROMPT, prompt, request.history, maxOutputTokens).collect { event ->
                val delta = when (event) {
                    is LlmStreamEvent.Usage -> {
                        usage = event
                        return@collect
                    }
                    is LlmStreamEvent.Text -> event.text
                }
                if (delta.isNotEmpty()) {
                    buffer.append(delta)
                    
                    // State machine to strip <think>...</think> on the fly
                    var i = 0
                    while (i < buffer.length) {
                        if (!insideThink) {
                            val thinkIdx = buffer.indexOf("<think>", i, ignoreCase = true)
                            if (thinkIdx == -1) {
                                // Check if we might be matching a partial <think>
                                val partialMatch = buffer.substring(i).let { remaining ->
                                    val upper = remaining.uppercase()
                                    "<THINK>".startsWith(upper)
                                }
                                if (partialMatch) {
                                    break // Wait for more tokens
                                }
                                // No <think> started, emit everything
                                val toEmit = notes.push(fence.push(buffer.substring(i)))
                                if (toEmit.isNotEmpty()) {
                                    accumulated.append(toEmit)
                                    emit(ChatChunk.Token(toEmit))
                                }
                                i = buffer.length
                            } else {
                                // Emit up to <think>
                                val toEmit = notes.push(fence.push(buffer.substring(i, thinkIdx)))
                                if (toEmit.isNotEmpty()) {
                                    accumulated.append(toEmit)
                                    emit(ChatChunk.Token(toEmit))
                                }
                                insideThink = true
                                i = thinkIdx + 7
                            }
                        } else {
                            val endIdx = buffer.indexOf("</think>", i, ignoreCase = true)
                            if (endIdx == -1) {
                                val partialMatch = buffer.substring(i).let { remaining ->
                                    val upper = remaining.uppercase()
                                    "</THINK>".startsWith(upper)
                                }
                                if (partialMatch) {
                                    break // Wait for more tokens
                                }
                                // Still inside <think>, consume everything
                                i = buffer.length
                            } else {
                                insideThink = false
                                i = endIdx + 8
                            }
                        }
                    }
                    if (i > 0) {
                        buffer.delete(0, i)
                    }
                }
            }
            if (!insideThink && buffer.isNotEmpty()) {
                val toEmit = notes.push(fence.push(buffer.toString()))
                if (toEmit.isNotEmpty()) {
                    accumulated.append(toEmit)
                    emit(ChatChunk.Token(toEmit))
                }
            }
            // Releases whatever was held back pending a possible closing fence, then whatever the
            // note gate is still holding (a stream that ended before any prose line arrived).
            listOf(notes.push(fence.flush()), notes.flush())
                .filter(String::isNotEmpty)
                .forEach {
                    accumulated.append(it)
                    emit(ChatChunk.Token(it))
                }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // CancellationException is an Exception subtype, so a bare `catch (_: Exception)` below
            // would also swallow real cancellation (e.g. the client disconnecting) and then try to
            // emit fallback chunks into an already-cancelled collector — that second emit throws
            // again, uncaught, which is what turns an ordinary disconnect into an unclean connection
            // reset instead of the graceful fallback this composer intends. Must propagate untouched.
            throw e
        } catch (e: Exception) {
            // Provider failure mid-stream → downgrade to deterministic fallback text. Logged
            // because the downgrade is otherwise invisible: the client sees a normal answer with
            // `composerId = template-chat-v1` and no way to tell a provider outage from a
            // deliberately deterministic deployment. The most common cause is the provider
            // exceeding CHAT_PROVIDER_TIMEOUT_MS, which produces boilerplate after a long wait —
            // worse UX than an error, so it has to be visible in the logs to be tuned.
            println(
                "chat-provider-failed after ${accumulated.length} chars: " +
                    "${e::class.simpleName}: ${e.message?.take(200)}"
            )
            // Usage that arrived before the failure is still the bill, so it is settled.
            settle()
            emit(
                ChatChunk.Fallback(
                    fallbackText(request, passages),
                    finishReason = "provider_failed",
                    completionTokens = usage?.billedOutputTokens,
                ),
            )
            return@flow
        }
        // Settled whatever the validator decides: a rejected answer was billed all the same.
        settle()
        val completionTokens = usage?.billedOutputTokens
        // Cleaned again at the end for the shapes only a whole answer reveals; the gate above has
        // already removed anything the user would otherwise have seen.
        val parsedExplanation = ModelOutputCleaner.clean(stripCodeFence(accumulated.toString())).trim()
        val valid = PositionChatValidator.validate(parsedExplanation, passages)
        if (valid != null) {
            emit(ChatChunk.Done(ID, completionTokens = completionTokens))
        } else {
            // A rejection is otherwise invisible in production — the client just sees a fallback
            // bubble with no way to tell a provider outage from a validator veto.
            println(
                "chat-validation-rejected ids=${passages.map(Passage::sourceId)} " +
                    "text=${parsedExplanation.take(400)}"
            )
            val reason = if (parsedExplanation.isEmpty()) "provider_empty" else "validation_rejected"
            emit(ChatChunk.Fallback(fallbackText(request, passages), finishReason = reason, completionTokens = completionTokens))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * What a turn costs once the provider has reported usage.
     *
     * Input is counted over everything the client sends (system prompt, history and user prompt)
     * and is never priced below the provider's own `prompt_tokens`. The reservation prices the user
     * prompt alone, which is fine for an estimate the settle-up will replace, but it is not the bill.
     * Measured on Gemini 3.8 (2026-11-28): a 1,566-char user prompt plus one history exchange was
     * billed 590 prompt tokens, while the user prompt alone estimates to 522. Settling on that would
     * charge less than the call cost, which this cap must not do.
     */
    private fun settledUsdCents(request: PositionChatRequest, prompt: String, usage: LlmStreamEvent.Usage): Double {
        val sentChars = SYSTEM_PROMPT.length + prompt.length + request.history.sumOf { it.content.length }
        val inputTokens = maxOf(ProviderCostBudget.estimatedInputTokens(sentChars), usage.promptTokens ?: 0)
        return budget.usdCents(inputTokens, usage.billedOutputTokens)
    }

    private fun userPrompt(request: PositionChatRequest, passages: List<Passage>): String = buildString {
        appendLine("ECO: ${request.eco ?: "unknown"}")
        appendLine("Moves: ${request.movesSan.takeLast(12).joinToString(" ")}")
        appendLine("Retrieved sources:")
        passages.forEach { appendLine("[${it.sourceId}] ${it.title}: ${it.text}") }
        appendLine("Player's Question: ${request.userMessage.trim()}")
        append("Answer in 1-2 short sentences using only these sources. ")
        // Synthesis, not quotation. The previous "reuse the sources' own wording" instruction was
        // written for a two-content-word overlap bar. That bar is now one word ([PositionChatValidator.MIN_SOURCE_OVERLAP]),
        // so an on-topic synthesized answer still validates — and reads as an answer instead of a restated passage.
        append("Answer the question directly, synthesizing the facts rather than quoting verbatim. ")
        // Placement matters as much as presence: an id after the closing period lands in the *next*
        // sentence once the validator splits, leaving the sentence it belongs to uncited.
        passages.firstOrNull()?.let { example ->
            append("Put a source id in square brackets INSIDE each sentence, immediately before ")
            append("its final period, like: White controls the center [${example.sourceId}]. ")
        }
        append("Use only these ids: ")
        append(passages.joinToString(", ") { "[${it.sourceId}]" })
    }

    /** Validated deterministic body carried by a [ChatChunk.Fallback] when the stream fails. */
    private fun fallbackText(request: PositionChatRequest, passages: List<Passage>): String {
        val moveLine = request.movesSan.takeLast(4).joinToString(" ").ifBlank { "this position" }
        val base = if (passages.isEmpty()) {
            "After $moveLine, focus on central control, piece development, and king safety."
        } else {
            val top = passages.first()
            "${top.title}: ${top.text.take(125)}"
        }
        return base.truncateAtWord(PositionChatValidator.MAX_OUTPUT_CHARS)
    }

    private fun stripCodeFence(text: String): String {
        val trimmed = text.trim()
        val match = CODE_FENCE.matchEntire(trimmed) ?: return trimmed
        return match.groupValues[1].trim()
    }

    /**
     * Removes a markdown code fence from a *stream*, where [stripCodeFence]'s whole-string regex
     * can't be applied because neither end has arrived yet.
     *
     * Two hold-backs, both minimal:
     * - **Opening fence.** Until the first non-blank text arrives, output is withheld: if it opens
     *   with ``` the whole opener line (``` plus any language tag) is dropped; otherwise everything
     *   is released unchanged and the stripper becomes a pass-through for the rest of the stream.
     * - **Closing fence.** A trailing run of up to three backticks is always withheld, since it may
     *   be the start of the closer. [flush] releases it if the stream ended without one.
     *
     * Consequence worth knowing: a reply legitimately ending in a backtick loses it. Chess prose
     * doesn't, and rendering ```json to the user is the worse failure.
     */
    internal class CodeFenceStripper {
        private var resolvedOpening = false
        private val pending = StringBuilder()

        fun push(text: String): String {
            pending.append(text)
            if (!resolvedOpening) {
                val lead = pending.toString().trimStart()
                if (lead.isEmpty()) return ""
                if (lead.length < 3 && "```".startsWith(lead)) return "" // still ambiguous
                if (lead.startsWith("```")) {
                    val newline = lead.indexOf('\n')
                    if (newline == -1) return "" // opener line incomplete, e.g. "```js"
                    pending.setLength(0)
                    pending.append(lead.substring(newline + 1))
                } else {
                    pending.setLength(0)
                    pending.append(lead)
                }
                resolvedOpening = true
            }
            val held = trailingBacktickRun()
            val out = pending.substring(0, pending.length - held)
            val tail = pending.substring(pending.length - held)
            pending.setLength(0)
            pending.append(tail)
            return out
        }

        fun flush(): String {
            val remainder = pending.toString()
            pending.setLength(0)
            return if (remainder.all { it == '`' }) "" else remainder
        }

        private fun trailingBacktickRun(): Int {
            var count = 0
            while (count < 3 && count < pending.length && pending[pending.length - 1 - count] == '`') count++
            return count
        }
    }

    companion object {
        private const val ID = "llm-chat-v1"
        private const val MAX_PROVIDER_INPUT_CHARS = 8_000
        /** Default output-token budget when `COACH_LLM_CHAT_MAX_OUTPUT_TOKENS` is unset. */
        const val DEFAULT_MAX_OUTPUT_TOKENS = 2048
        private const val SYSTEM_PROMPT =
            "You are a chess position coach answering the player's question. " +
                "Use only the supplied passages. Do not mention engine depth, ratings, or unsupported claims."
        private val CODE_FENCE = Regex(
            "^```(?:json)?\\s*\\n?([\\s\\S]*?)\\n?```\\s*$",
            RegexOption.IGNORE_CASE,
        )
    }
}

/**
 * One element of a provider stream: a fragment of the assistant reply, or the provider's usage
 * report for the call.
 */
sealed interface LlmStreamEvent {
    data class Text(val text: String) : LlmStreamEvent

    /**
     * What the provider says it billed. At most one per stream, after the last [Text], and only for
     * a stream that completed. [billedOutputTokens] includes reasoning tokens
     * (see [OpenAiCompatibleLlmClient.Usage.billedOutputTokens]); [promptTokens] is null when the
     * provider reports output only.
     */
    data class Usage(val promptTokens: Int?, val billedOutputTokens: Int) : LlmStreamEvent
}

/**
 * Streaming provider client. [streamGenerate] emits [LlmStreamEvent.Text] deltas for the assistant
 * reply, then an [LlmStreamEvent.Usage] if the provider reported one. The history turns let the
 * provider carry multi-turn context; the caller pins the grounding passages into the system/user
 * prompt so they survive every turn.
 */
fun interface StreamingLlmClient {
    fun streamGenerate(
        systemPrompt: String,
        userPrompt: String,
        history: List<ChatTurn>,
        maxOutputTokens: Int,
    ): Flow<LlmStreamEvent>
}

/**
 * OpenAI-compatible streaming client (z.ai GLM, OpenAI, …). Parses `data:` SSE lines from the
 * provider's `/chat/completions` stream: reads `choices[0].delta.content` and stops on
 * `data: [DONE]`. Cancelling the collecting Job aborts the upstream HTTP stream.
 *
 * **Usage has to be asked for.** A streamed completion carries no `usage` unless the request sends
 * `stream_options.include_usage`. Without it the chat route's [SpendLedger] reservation is never
 * settled: each chat is charged at the full expected cost, and the daily cap trips about 8x early
 * against Gemini 3.8 at `low` reasoning. Providers differ in where the usage goes. OpenAI sends a
 * final chunk with `choices: []`. Gemini's OpenAI-compatible endpoint puts a cumulative `usage` on
 * every chunk, and sends none at all without the option (both measured 2026-11-28). Either way the
 * last value seen is the total.
 */
class OpenAiCompatibleStreamingLlmClient(
    private val apiKey: String,
    private val endpoint: URI,
    private val model: String,
    private val httpClient: HttpClient = HttpClient.newHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    /**
     * Default only — production wires `CHAT_PROVIDER_TIMEOUT_MS` from `Application.selectChatComposer`,
     * so raising this alone changes nothing that is deployed. Kept aligned with that constant (20 s),
     * which is itself aligned with `AiRoutePolicies.positionChat`'s `completeMs`: past that the client
     * has already given up on the turn, and a late downgrade to template text is a worse outcome to
     * have waited for than an error.
     */
    private val requestTimeout: java.time.Duration = java.time.Duration.ofSeconds(20),
    private val reasoningEffort: String? = null,
) : StreamingLlmClient {
    override fun streamGenerate(
        systemPrompt: String,
        userPrompt: String,
        history: List<ChatTurn>,
        maxOutputTokens: Int,
    ): Flow<LlmStreamEvent> = flow {
        val messages = buildList {
            add(ChatMessage("system", systemPrompt))
            // Bounded history keeps multi-turn context but cannot exceed the provider input budget.
            history.takeLast(MAX_HISTORY_TURNS).forEach { turn ->
                if (turn.role == "user" || turn.role == "assistant") add(ChatMessage(turn.role, turn.content))
            }
            add(ChatMessage("user", userPrompt))
        }
        val payload = json.encodeToString(
            StreamChatRequest(
                model = model, messages = messages, temperature = 0.2, maxTokens = maxOutputTokens,
                reasoningEffort = reasoningEffort,
                stream = true,
                streamOptions = StreamOptions(includeUsage = true),
            ),
        )
        val request = HttpRequest.newBuilder(endpoint)
            .timeout(requestTimeout)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build()
        // Read the upstream SSE lazily from the response input stream; cancelling this flow's
        // collecting Job closes the stream via the `use` block (and the request timeout bounds a
        // runaway provider). A `yield()` between lines gives cancellation a suspension checkpoint.
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() !in 200..299) {
            // Swallowing this silently yields an empty stream, which then fails validation and
            // surfaces as a generic fallback bubble — indistinguishable from a bad LLM answer.
            val body = runCatching { response.body().use { it.readBytes().decodeToString() } }
                .getOrElse { "<unreadable>" }
            println("llm-provider-error status=${response.statusCode()} model=$model body=${body.take(400)}")
            return@flow
        }
        var deltas = 0
        // Non-SSE lines are buffered so a one-shot JSON completion can still be recovered below.
        val unstreamed = StringBuilder()
        var usage: OpenAiCompatibleLlmClient.Usage? = null
        var completed = false
        response.body().use { input ->
            input.bufferedReader().use { reader ->
                while (true) {
                    val data = reader.readLine() ?: break
                    if (data == "data: [DONE]" || data.isEmpty()) {
                        if (data == "data: [DONE]") {
                            completed = true
                            break
                        }
                        continue
                    }
                    if (!data.startsWith("data:")) {
                        unstreamed.append(data)
                        continue
                    }
                    val jsonPayload = data.removePrefix("data:").trim()
                    if (jsonPayload.isEmpty()) continue
                    if (jsonPayload == "[DONE]") {
                        completed = true
                        break
                    }
                    val chunk = runCatching { json.decodeFromString<StreamChatResponse>(jsonPayload) }.getOrNull()
                        ?: continue
                    chunk.usage?.let { usage = it }
                    val delta = chunk.choices.firstOrNull()?.delta?.content
                    if (!delta.isNullOrEmpty()) {
                        deltas++
                        emit(LlmStreamEvent.Text(delta))
                        yield()
                    }
                }
            }
        }
        // The provider answered a stream request with a whole completion — emit it as one chunk
        // rather than dropping the reply and surfacing an unexplained fallback.
        if (deltas == 0 && unstreamed.isNotEmpty()) {
            val oneShot = runCatching { json.decodeFromString<StreamChatResponse>(unstreamed.toString()) }.getOrNull()
            // A whole JSON body cannot be cut off and still parse, so its usage is final.
            oneShot?.usage?.let {
                usage = it
                completed = true
            }
            val whole = oneShot?.choices?.firstOrNull()?.let { it.message?.content ?: it.delta.content }
            if (!whole.isNullOrEmpty()) {
                // Named in the log because it is invisible everywhere else: the response is
                // well-formed, validated, and indistinguishable downstream from a streamed one —
                // except that the user watched a blank panel for the whole generation and then got
                // the answer in one jump. Measured against the deployment on 2026-08-05: TTFT 10.9 s
                // followed by the entire answer as a single SSE `token` event. If this line appears,
                // the batching is the provider's; if it does not and turns still arrive whole, the
                // provider is streaming a single large delta instead.
                println("chat-provider-oneshot model=$model chars=${whole.length} — no SSE deltas; the UI cannot stream this turn")
                emit(LlmStreamEvent.Text(whole))
            }
        } else if (deltas == 1) {
            println("chat-provider-single-delta model=$model — provider streamed the whole answer as one delta")
        }
        // Only a completed stream's usage is the bill. Gemini's is cumulative per chunk, so a
        // stream that broke off mid-answer carries a partial count for a call the provider may
        // still bill in full. Reporting nothing then leaves the caller's reservation standing.
        val reported = usage?.takeIf { completed }
        val billed = reported?.billedOutputTokens
        if (reported != null && billed != null) {
            emit(LlmStreamEvent.Usage(promptTokens = reported.promptTokens, billedOutputTokens = billed))
        } else {
            println("chat-provider-no-usage model=$model completed=$completed — the spend ledger keeps the expected cost")
        }
    }.flowOn(Dispatchers.IO)

    @Serializable
    private data class StreamChatRequest(
        val model: String,
        val messages: List<ChatMessage>,
        val temperature: Double,
        @SerialName("max_tokens") val maxTokens: Int,
        @SerialName("reasoning_effort") val reasoningEffort: String? = null,
        // Required rather than defaulted: Json's default encodeDefaults=false must still send it.
        @SerialName("stream") val stream: Boolean,
        // Required for the same reason. Without it no usage comes back and the spend ledger cannot
        // settle; see the class KDoc.
        @SerialName("stream_options") val streamOptions: StreamOptions,
    )

    @Serializable
    private data class StreamOptions(@SerialName("include_usage") val includeUsage: Boolean)

    @Serializable
    private data class ChatMessage(val role: String, val content: String)

    /** `usage` is shared with the one-shot client so both read billed output the same way. */
    @Serializable
    private data class StreamChatResponse(
        val choices: List<Choice> = emptyList(),
        val usage: OpenAiCompatibleLlmClient.Usage? = null,
    ) {
        /**
         * `delta` is the streaming shape; `message` is the one-shot shape. An OpenAI-compatible
         * provider may answer a `stream:true` request with a plain JSON completion (Gemini does
         * this for cache hits), so both have to be understood or the reply is silently dropped.
         */
        @Serializable
        data class Choice(val delta: Delta = Delta(), val message: Delta? = null)
    }

    @Serializable
    private data class Delta(val content: String? = null)

    private companion object {
        const val MAX_HISTORY_TURNS = 12
    }
}

/**
 * Grounding validator for streamed chat output. Mirrors [OpeningExplanationValidator] but is
 * slightly more permissive (1-3 sentences, not strictly 2-3) since chat answers vary in length.
 * The same forbidden-phrase, citation, and token-overlap rules apply — the latter at the relaxed
 * [MIN_SOURCE_OVERLAP] bar — so chat cannot leak engine depth/ratings or make unsupported certainty
 * claims. Returns the trimmed text on success, `null` on any failure (→ the composer emits a
 * [ChatChunk.Fallback]).
 *
 * The overlap bar is one content word, not the two [OpeningExplanationValidator] originally
 * used: a chat answer is asked to answer the question rather than quote the corpus, and at two words
 * a correct synthesis was rejected while verbatim copying sailed through. One word still keeps the
 * sentence *anchored* to the passage it cites — dropping the rule entirely would accept any fluent
 * sentence that ends in a valid id, which is the one failure mode retrieval grounding exists to
 * prevent (see "Cloud retrieval" in CLAUDE.md: every wrong answer measured live was fluent, cited
 * and validator-approved).
 */
object PositionChatValidator {
    const val MAX_OUTPUT_CHARS = 400

    /**
     * Content words a sentence must share with the passage it cites — the same relaxed bar as
     * [OpeningExplanationValidator.MIN_SOURCE_OVERLAP], referenced rather than copied so the two
     * cannot drift apart.
     *
     * Kept as a bar rather than dropped: with no anchor at all, the only remaining grounding check is
     * that a sentence carries a *known* id, and the id is the one thing a model copies reliably from
     * its prompt. Fluent invention about a different position would then validate, and this route has
     * no second line of defence — [PositionChatService] streams whatever validates straight to the user.
     */
    const val MIN_SOURCE_OVERLAP = OpeningExplanationValidator.MIN_SOURCE_OVERLAP

    private val forbiddenPhrases = listOf(
        "i think stockfish",
        "probably depth",
        "stockfish thinks",
        "engine depth",
        "elo ",
        "rating of",
    )
    private val citation = Regex("\\[([^]\\s]+)]")
    private val words = Regex("[a-z0-9]+")
    private val unsupportedCertainty = listOf("forced mate", "guaranteed win", "winning by force", "forces checkmate")
    private val stopWords = setOf(
        "a", "an", "and", "are", "as", "at", "be", "because", "by", "for", "from", "in", "is",
        "it", "of", "on", "or", "that", "the", "this", "to", "with", "your",
    )

    fun validate(rawText: String, passages: List<Passage>): String? {
        val text = rawText.trim()
        if (text.isEmpty() || text.length > MAX_OUTPUT_CHARS) return null
        val lower = text.lowercase()
        if (forbiddenPhrases.any(lower::contains)) return null
        val byId = passages.associateBy(Passage::sourceId)
        if (byId.isEmpty()) return null
        val sentences = text.split(Regex("(?<=[^0-9][.!?])\\s+(?=[A-Z\"'])")).filter(String::isNotBlank)
        if (sentences.isEmpty() || sentences.size > 4) return null
        if (sentences.any { sentence ->
                val cited = citation.findAll(sentence).map { it.groupValues[1] }.toList()
                if (cited.isEmpty() || cited.any { it !in byId }) return@any true
                val sourceText = cited.joinToString(" ") { id ->
                    byId.getValue(id).let { "${it.title} ${it.text}" }
                }.lowercase()
                val sourceTokens = words.findAll(sourceText).map { it.value }.filter { it !in stopWords }.toSet()
                val claimTokens = words.findAll(sentence.lowercase())
                    .map { it.value }
                    .filter { it.length >= 4 && it !in stopWords }
                    .filterNot { token -> cited.any { id -> token in id.lowercase() } }
                    .toSet()
                claimTokens.intersect(sourceTokens).size < MIN_SOURCE_OVERLAP ||
                    unsupportedCertainty.any { phrase -> phrase in sentence.lowercase() && phrase !in sourceText }
            }) return null
        return text
    }
}

/**
 * Orchestrator for the position-chat stream, mirroring [OpeningService] but for a streaming
 * reply. Validates the request (same FEN/SAN/ECO/locale rules), re-pins retrieval on every turn so
 * grounding never drops out of multi-turn context, then delegates to the [streamingChatComposer].
 *
 * Retrieval runs lazily within the flow on the IO dispatcher. A retrieval failure emits a terminal
 * error event; cancelling collection also cancels the provider stream.
 */
class PositionChatService(
    private val dependencies: ChatServerDependencies,
) {
    suspend fun chat(request: PositionChatRequest): Flow<ChatChunk> {
        validateRequest(request)
        return flow {
            val startedAt = System.nanoTime()
            val retrieval = try {
                withContext(Dispatchers.IO) {
                    dependencies.passageRepository.retrieve(
                        query = PositionChatQueryBuilder.build(request),
                        limit = RETRIEVAL_LIMIT,
                        movesSan = request.movesSan,
                        eco = request.eco,
                    )
                }
            } catch (e: Exception) {
                emit(ChatChunk.Error(e.message))
                return@flow
            }
            dependencies.streamingChatComposer.streamCompose(
                // Same reason as the opening route: clients send eco = null, so the composer's ECO
                // line is "unknown" unless the server hands back the one it resolved from the
                // move prefix.
                request.copy(eco = retrieval.resolvedEco ?: request.eco),
                retrieval.passages,
            ).collect { chunk ->
                // Diagnostics go out immediately *before* the terminal chunk, so a client that
                // stops reading at `done`/`fallback` has already seen them.
                terminalSummary(chunk)?.let { summary ->
                    emit(
                        ChatChunk.Diagnostics(
                            CloudDiagnostics(
                                releaseVersion = dependencies.releaseVersion,
                                corpus = dependencies.corpusStatusReader.readOrUnavailable(),
                                retrievedPassageIds = retrieval.passages.map(Passage::sourceId),
                                composerId = summary.composerId,
                                finishReason = summary.finishReason,
                                latencyMs = ((System.nanoTime() - startedAt) / 1_000_000).coerceAtLeast(0),
                                completionTokens = summary.completionTokens,
                                rawProviderOutput = summary.rawProviderOutput
                                    ?.takeIf { dependencies.includeRawDiagnostics }
                                    ?.take(MAX_RAW_DIAGNOSTICS_CHARS),
                            )
                        )
                    )
                }
                emit(chunk)
            }
        }
    }

    /** The diagnostic fields a terminal chunk carries, or null for a non-terminal one. */
    private data class TerminalSummary(
        val composerId: String,
        val finishReason: String,
        val completionTokens: Int?,
        val rawProviderOutput: String?,
    )

    private fun terminalSummary(chunk: ChatChunk): TerminalSummary? = when (chunk) {
        is ChatChunk.Done -> TerminalSummary(
            composerId = chunk.composerId,
            finishReason = "completed",
            completionTokens = chunk.completionTokens,
            rawProviderOutput = chunk.rawProviderOutput,
        )
        is ChatChunk.Fallback -> TerminalSummary(
            composerId = TemplateChatComposer.ID,
            finishReason = chunk.finishReason,
            completionTokens = chunk.completionTokens,
            rawProviderOutput = chunk.rawProviderOutput,
        )
        is ChatChunk.Token, is ChatChunk.Diagnostics, is ChatChunk.Error -> null
    }

    private fun validateRequest(request: PositionChatRequest) {
        require(request.fen.isNotBlank() && request.fen.length <= MAX_FEN_LENGTH && FEN.matches(request.fen)) {
            "fen is malformed or too long"
        }
        require(request.movesSan.size <= MAX_MOVES) { "movesSan must contain at most $MAX_MOVES entries" }
        require(request.movesSan.all { it.length <= MAX_SAN_LENGTH && SAN.matches(it) }) {
            "movesSan contains a malformed move"
        }
        require(request.history.size <= MAX_HISTORY) { "history must contain at most $MAX_HISTORY turns" }
        require(request.history.all { (it.role == "user" || it.role == "assistant") && it.content.length <= MAX_TURN_CHARS }) {
            "history contains an invalid turn"
        }
        require(request.userMessage.isNotBlank() && request.userMessage.length <= MAX_USER_MESSAGE_CHARS) {
            "userMessage is missing or too long"
        }
        val eco = request.eco
        require(eco == null || ECO.matches(eco)) { "eco must be a valid ECO code" }
        val locale = request.locale
        require(locale == null || (locale.length <= MAX_LOCALE_LENGTH && LOCALE.matches(locale))) {
            "locale is malformed or too long"
        }
    }

    companion object {
        private const val RETRIEVAL_LIMIT = 4

        /**
         * Cap on the raw model output echoed back under `COACH_DIAGNOSTICS_RAW=1`. Bounded because
         * this rides the SSE stream to the client, and a reasoning model's raw output can be
         * multiples of its visible answer.
         */
        private const val MAX_RAW_DIAGNOSTICS_CHARS = 4_000
        private const val MAX_MOVES = 20
        private const val MAX_FEN_LENGTH = 128
        private const val MAX_SAN_LENGTH = 16
        private const val MAX_LOCALE_LENGTH = 64
        private const val MAX_HISTORY = 12
        private const val MAX_TURN_CHARS = 500
        private const val MAX_USER_MESSAGE_CHARS = 500
        private val FEN = Regex("[prnbqkPRNBQK1-8/ wbKQkq\\-a-h0-9]+")
        private val SAN = Regex("[KQRBNOa-hx1-8=+#-]+")
        private val ECO = Regex("[A-E][0-9]{2}[a-z]?")
        private val LOCALE = Regex("[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*")
    }
}

object PositionChatQueryBuilder {
    private const val MAX_OPENING_MOVES = 12

    fun build(request: PositionChatRequest): String = buildString {
        append(request.movesSan.take(MAX_OPENING_MOVES).joinToString(" "))
        append(' ')
        append(request.userMessage.take(MAX_QUERY_CHARS).trim())
    }.trim()

    private const val MAX_QUERY_CHARS = 200
}

/**
 * Server dependencies for the chat route. Shares [passageRepository] with the
 * opening-explainer route (same retrieval index); the chat composer is distinct.
 */
data class ChatServerDependencies(
    val passageRepository: PassageRetriever,
    val streamingChatComposer: StreamingChatComposer,
    val releaseVersion: String = "unknown",
    val corpusStatusReader: CorpusStatusReader = CorpusStatusReader { com.example.coachapi.CorpusDiagnostics(ready = false) },
    val includeRawDiagnostics: Boolean = false,
)
