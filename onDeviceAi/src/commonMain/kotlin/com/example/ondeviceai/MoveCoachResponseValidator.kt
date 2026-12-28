package com.example.ondeviceai

/**
 * Gates honesty, echoed scaffolding, restatement, length, grounding, and — since the move to a
 * model fluent enough to assert things — reason-faithfulness and piece-type.
 *
 * See `docs/benchmarks/on-device-ai/move-coach-quality-axes.md`, which measured the last two failing
 * on 3/10 and 1/10 while every case passed this validator. It still does not check whether the
 * *reasoning* is sound, only whether the claims are supported by the supplied facts.
 */
object MoveCoachResponseValidator {

    val FORBIDDEN_PHRASES = listOf(
        "i think stockfish",
        "probably depth",
        "stockfish thinks",
        "engine depth",
        "elo ",
        "rating of",
    )

    fun groundingTokens(request: MoveCoachRequest): List<String> {
        val tokens = mutableSetOf<String>()
        val uci = request.moveUci.lowercase()
        if (uci.isNotEmpty()) {
            tokens += uci
            if (uci.length >= 4) {
                tokens += uci.substring(0, 2)
                tokens += uci.substring(2, 4)
            }
        }
        request.moveDisplay.lowercase()
            .replace(Regex("[^a-z0-9]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .forEach { tokens += it }
        return tokens.toList()
    }

    fun validate(rawText: String, request: MoveCoachRequest): Result {
        val text = normalize(rawText)
        if (text.isEmpty()) {
            // Distinguished because the two want opposite fixes and looked identical in the log:
            // "empty response" sends you hunting for a broken generator, when the generator worked
            // fine and simply ran out of budget mid-deliberation. See MAX_OUTPUT_TOKENS_STRICT.
            val unterminatedThink = rawText.contains("<think>", ignoreCase = true) &&
                !rawText.contains("</think>", ignoreCase = true)
            return Result.Invalid(
                if (unterminatedThink) "model spent its entire budget reasoning and never answered"
                else "empty response",
            )
        }
        val dedupedText = deduplicateSentences(text)
        
        // Length runs first, after deduplication, and **trims rather than rejects**.
        //
        // Every rule below is a quality judgement — an echoed example, an ungrounded answer and a
        // forbidden phrase are all things the user must not see. Length is not: it is a layout
        // constraint, the panel sits under a board on a phone. Rejecting on it threw away answers
        // that were correct, grounded and about the right move for being a sentence too long, and
        // handed the user the template instead.
        //
        // Trimming must happen *before* quality checks, so that we validate exactly what the user
        // will see. Otherwise, an answer might pass the `explains` check because of a concept word
        // in a sentence that is subsequently trimmed away.
        val fitted = trimToBudget(dedupedText, MoveCoachPromptBuilder.MAX_OUTPUT_CHARS)
            ?: return Result.Invalid(
                "no complete sentence fits in ${MoveCoachPromptBuilder.MAX_OUTPUT_CHARS} chars",
            )

        val lower = fitted.lowercase()
        FORBIDDEN_PHRASES.firstOrNull { lower.contains(it) }?.let { phrase ->
            return Result.Invalid("forbidden phrase: $phrase")
        }
        // Small models copy the prompt's few-shot examples instead of describing the move (observed
        // on-device: gemma3-270m returned style example #1 plus the old `Bad:` filler, verbatim).
        // Rejecting here routes the orchestrator straight to the deterministic fallback (there is
        // no retry loop — a validation failure emits MoveCoachFallback immediately), which is
        // actually about *this* move. Never show the user the prompt back.
        if (isEchoedScaffolding(fitted)) {
            return Result.Invalid("echoed a prompt example instead of describing the move")
        }
        if (isEchoedPrompt(fitted, request)) {
            return Result.Invalid("echoed the prompt instead of answering it")
        }
        // Grounded *and* explanatory. Naming the move used to be enough on its own, so "You played
        // Nf3." passed: grounded, short, not a forbidden phrase, not a verbatim prompt line — and
        // worth nothing. That mattered little while the fallback was "The position stays roughly
        // balanced.", and matters a lot now the fallback names the pieces involved, because an
        // accepted restatement *replaces* a sentence that actually said something.
        //
        // So the bar is a concept, not a noun. Piece names and squares are the "what", which the
        // user watched themselves play; only [CONCEPT_VOCAB] is the "why".
        val tokens = groundingTokens(request)
        val mentionsMove = tokens.any { lower.contains(it) }
        val explains = CONCEPT_VOCAB.any { lower.contains(it) }
        if (!mentionsMove && !explains) {
            return Result.Invalid("response is not grounded in the move or chess vocabulary")
        }
        if (!explains) {
            return Result.Invalid("restates the move without explaining it")
        }

        val reasonFaithfulnessError = validateReasonFaithfulness(fitted, request)
        if (reasonFaithfulnessError != null) {
            return Result.Invalid(reasonFaithfulnessError)
        }

        val pieceTypeError = validatePieceType(fitted, request)
        if (pieceTypeError != null) {
            return Result.Invalid(pieceTypeError)
        }

        val attributionError = validateBetterMoveAttribution(fitted, request)
        if (attributionError != null) {
            return Result.Invalid(attributionError)
        }

        val fileClaimError = validateFileClaim(fitted, request)
        if (fileClaimError != null) {
            return Result.Invalid(fileClaimError)
        }

        val diagonalClaimError = validateDiagonalClaim(fitted, request)
        if (diagonalClaimError != null) {
            return Result.Invalid(diagonalClaimError)
        }

        val weaknessOwnerError = validateWeaknessOwner(fitted, request)
        if (weaknessOwnerError != null) {
            return Result.Invalid(weaknessOwnerError)
        }

        val moveClassError = validateMoveClassWords(fitted, request)
        if (moveClassError != null) {
            return Result.Invalid(moveClassError)
        }

        // Last, so a row an older rule already rejected keeps that rule's reason and device runs
        // scored before these existed differ only in the rows these add.
        val betterMoveRankingError = validateBetterMoveRanking(fitted, request)
        if (betterMoveRankingError != null) {
            return Result.Invalid(betterMoveRankingError)
        }

        val tacticClaimError = validateTacticClaim(fitted, request)
        if (tacticClaimError != null) {
            return Result.Invalid(tacticClaimError)
        }

        val engineTopChoiceError = validateEngineTopChoiceClaim(fitted, request)
        if (engineTopChoiceError != null) {
            return Result.Invalid(engineTopChoiceError)
        }

        val centerClaimError = validateCenterClaim(fitted, request)
        if (centerClaimError != null) {
            return Result.Invalid(centerClaimError)
        }

        val betterMoveAsReplyError = validateBetterMoveAsReply(fitted, request)
        if (betterMoveAsReplyError != null) {
            return Result.Invalid(betterMoveAsReplyError)
        }

        return Result.Valid(fitted)
    }

    /** The class names a model uses as a verdict, keyed by the `MoveClass` each one asserts. */
    private val CLASS_WORDS = mapOf(
        "inaccuracy" to "INACCURACY",
        "mistake" to "MISTAKE",
        "blunder" to "BLUNDER",
    )

    private const val COPULA = """\b(?:is|was|be|been|seems|seemed|looks|looked|'s)\s+"""
    private const val DEGREE = """(?:(?:a bit|a little|quite|rather|very|too|somewhat|slightly|pretty|really|fairly)\s+)*"""

    /** "g4 was a mistake", "it's a serious blunder": a class word as the verdict of a copula. */
    private val CLASS_VERDICT = Regex("""$COPULA(?:a|an)\s+(?:[a-z]+\s+)?(inaccuracy|mistake|blunder)\b""")

    /**
     * "Rh3 was bad", "a6 is risky", "c4 was a weak move", "b4 was a poor choice". The article form
     * needs a move noun after the word, so "is a bad bishop" and "is a weak square", chess terms
     * about a piece or a square, never match.
     */
    private val BAD_VERDICTS = listOf(
        Regex("""$COPULA$DEGREE(bad|risky|weak|poor)\b"""),
        Regex("""$COPULA(?:a|an)\s+$DEGREE(bad|risky|weak|poor)\s+(?:move|choice|idea|decision|option|play)\b"""),
    )

    /** "which makes the move risky": the object names the move, so there is no subject to check. */
    private val MAKES_IT_BAD = Regex("""\bmak(?:es|ing|e)\s+(?:it|the move|this move)\s+$DEGREE(bad|risky|weak|poor)\b""")

    /** Classes the board paints green with nothing given up: a verdict of bad there is false. */
    private val UNFLAWED_CLASSES = setOf("BEST", "EXCELLENT")

    /** Pronouns that stand for the played move as a copula's subject. */
    private val VERDICT_PRONOUNS = setOf("it", "this", "that", "which")

    /**
     * Nouns that name the played move as a subject, but only after [MOVE_NOUN_DETERMINERS]: "your
     * move was a mistake" is the player's, "your opponent's last move was a blunder" is not.
     */
    private val MOVE_NOUNS = setOf("move", "push", "choice")
    private val MOVE_NOUN_DETERMINERS = setOf(
        "the", "this", "that", "your", "pawn", "knight", "bishop", "rook", "queen", "king",
    )

    /**
     * Rejects a verdict word that contradicts the move's grade.
     *
     * The prompt states the class ("Engine assessment of that move: blunder."), and the model
     * restates it in its own words, sometimes as the wrong class. From the December 2026 blind audit
     * (`docs/benchmarks/on-device-ai/move-coach-baseline-prompt-2026-12.md`), all accepted by every
     * other rule:
     *
     * - *"g5 was a mistake because the pawn is attacked and nothing is defending it."* — a blunder.
     * - *"g4 was a mistake because it reduces your chances of winning by six percent."* — an
     *   inaccuracy.
     * - *"a6 is risky because it creates a pawn push that threatens something."* — the best move.
     *
     * Two checks. A class word used as a verdict ("a mistake", "an inaccuracy", "a blunder") must
     * name the move's own class, so "a mistake" passes for a MISTAKE and is rejected for anything
     * else, a GOOD move included. And a BEST or EXCELLENT move must not be called bad, risky, weak
     * or poor, because it gave up little or nothing. GOOD moves are left out of the second check on
     * purpose: they can cost a few percent, and "risky" about one that leaves a pawn hanging is fair.
     *
     * Kept narrow to keep false rejections rare:
     * - **Verdict shapes only.** The verdict must follow a copula directly, so a negated one ("is not
     *   a mistake", "wasn't bad") cannot match, nor can "rather than a blunder".
     * - **About the played move.** The copula's subject must be the move itself or `it`/`this`/
     *   `which`/`the move`, so "Black's reply was a blunder" and "the pawn on d5 is weak" pass.
     * - **Not about the engine's move.** A sentence naming the better move and not the played one
     *   is skipped, as in [validateBetterMoveAttribution].
     *
     * Skipped when the request carries no class.
     */
    internal fun validateMoveClassWords(text: String, request: MoveCoachRequest): String? {
        val actual = request.moveClassName?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        val better = request.betterMoveDisplay?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        val played = request.moveDisplay.trim().lowercase()
        for (sentence in splitSentences(text)) {
            // Curly apostrophes, so "it’s" reads like "it's".
            val lower = sentence.lowercase().replace('’', '\'')
            if (better != null && containsMoveToken(lower, better) &&
                !(played.isNotEmpty() && containsMoveToken(lower, played))
            ) continue

            for (match in CLASS_VERDICT.findAll(lower)) {
                if (!isAboutPlayedMove(lower, match.range.first, played)) continue
                val word = match.groupValues[1]
                if (CLASS_WORDS[word] != actual) return contradiction(word, actual)
            }
            if (actual !in UNFLAWED_CLASSES) continue
            for (pattern in BAD_VERDICTS) {
                for (match in pattern.findAll(lower)) {
                    if (isAboutPlayedMove(lower, match.range.first, played)) {
                        return contradiction(match.groupValues[1], actual)
                    }
                }
            }
            for (match in MAKES_IT_BAD.findAll(lower)) {
                if (!isNegated(lower, match.range.first)) return contradiction(match.groupValues[1], actual)
            }
        }
        return null
    }

    private fun contradiction(word: String, actual: String) =
        "move-class word contradicts the assessment: '$word' for ${actual.lowercase()}"

    /**
     * True when the subject of the copula at [copulaAt] is the played move or a word standing for
     * it: "gxh5 is bad", "It was a mistake", "this pawn push was risky". Only the last word or two
     * before the copula are read.
     */
    private fun isAboutPlayedMove(lower: String, copulaAt: Int, played: String): Boolean {
        val words = lower.substring(0, copulaAt).split(' ')
            .map { word -> word.trim { !it.isLetterOrDigit() && it !in "+#=" } }
            .filter { it.isNotEmpty() }
        val subject = words.lastOrNull() ?: return false
        // "'s" is a copula only after a pronoun; "this move's weak point" is a possessive.
        if (lower[copulaAt] == '\'') return subject == "it" || subject == "that"
        if (subject in VERDICT_PRONOUNS) return true
        if (subject in MOVE_NOUNS) return words.getOrNull(words.size - 2) in MOVE_NOUN_DETERMINERS
        return played.isNotEmpty() && (subject == played || subject == played.trimEnd('+', '#', '!', '?'))
    }

    /** True when one of the two words before [index] negates what follows: "doesn't make it risky". */
    private fun isNegated(lower: String, index: Int): Boolean {
        val before = lower.substring(0, index).split(' ').filter { it.isNotEmpty() }.takeLast(2)
        return before.any { it == "not" || it == "never" || it.endsWith("n't") }
    }

    /** Capture claims that name what was taken. "takes space" is not one of these. */
    private val CAPTURE_OBJECT_PHRASES = listOf(
        "takes the", "takes a ", "take the", "wins the", "wins a ", "grabs the", "snags the",
    )

    private fun containsWord(text: String, word: String): Boolean {
        return text.lowercase().split(Regex("[^a-z0-9]+")).contains(word)
    }

    internal fun validateReasonFaithfulness(text: String, request: MoveCoachRequest): String? {
        val moveLower = request.moveDisplay.lowercase()
        val hasCheckFact = moveLower.contains("+") || moveLower.contains("#") || request.motifs.contains("check") || request.motifs.contains("checkmate")
        val hasMateFact = moveLower.contains("#") || request.motifs.contains("checkmate")
        val hasCaptureFact = moveLower.contains("x") || request.motifs.any { it in setOf("capture", "recapture", "material-swing", "hangs-piece") }

        if (!hasMateFact && (containsWord(text, "mate") || containsWord(text, "checkmate"))) {
            return "unsupported claim: mate"
        }
        if (!hasCheckFact && containsWord(text, "check")) {
            return "unsupported claim: check"
        }
        // "takes"/"take" as bare words are not capture claims — "takes space", "takes control" and
        // "takes aim" are ordinary chess prose, and rejecting them threw away good answers. Only a
        // capture *with an object* counts, alongside the unambiguous verbs.
        val lower = text.lowercase()
        val claimsCapture = containsWord(text, "capture") || containsWord(text, "captures") ||
            containsWord(text, "material") || CAPTURE_OBJECT_PHRASES.any { it in lower }
        if (!hasCaptureFact && claimsCapture) {
            return "unsupported claim: capture/material"
        }

        return null
    }

    /** Connectives that introduce a *reason*. Deliberately not "which"/"that" — those introduce a
     * comparison ("e4, which was stronger"), which the facts do support. */
    private val CAUSAL_MARKERS = listOf(
        "because", "since ", "as it ", "as this ", "in order to", "so that", "due to",
    )

    /**
     * Rejects an explanation of the move the *engine* preferred.
     *
     * The prompt supplies `betterMoveDisplay` as a bare move and no reason for it — the assessment
     * knows the engine chose it, never why. So any causal clause about that move is invented by
     * construction, and the shape it takes is a motif belonging to the played move being reattached
     * to the better one. Measured on-device (nano-v3, 2026-08-15): the facts carried motif
     * `develops` for the played `Nh3`, and the answer was *"The engine thought e4 would have been a
     * better choice instead, because it develops a piece"* — e4 develops nothing, and every other
     * gate passed it. Both `validateReasonFaithfulness` and ferryman's independent tag scorer are
     * blind to it: the concept *is* supplied, so a bag-of-concepts check sees no invention. Only
     * attribution distinguishes them.
     *
     * Scoped to a sentence that names the better move and **not** the move played: a sentence naming
     * both can attach its reason to either, and rejecting that would throw away answers that
     * correctly explain the user's own move while mentioning the alternative.
     */
    internal fun validateBetterMoveAttribution(text: String, request: MoveCoachRequest): String? {
        val better = request.betterMoveDisplay?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val played = request.moveDisplay.trim().lowercase()
        for (sentence in splitSentences(text)) {
            val lower = sentence.lowercase()
            if (!containsMoveToken(lower, better)) continue
            if (played.isNotEmpty() && containsMoveToken(lower, played)) continue
            if (CAUSAL_MARKERS.any { lower.contains(it) }) {
                return "explains why the engine's move was better, which the facts do not say"
            }
        }
        return null
    }

    /**
     * Extends [validateBetterMoveAttribution] to two more claims about the engine's move, both
     * found by the 2026-12-12 blind audit of Foundation Models
     * (`docs/benchmarks/on-device-ai/foundation-models-coach-audit-2026-12.md`). It is a separate
     * function only so that [validate] can run it after the older rules, which keep their reasons.
     *
     * - **Ranking it when the move played was graded BEST.** *"The engine found d5 as a better
     *   option"*, *"h3 was the preferred move"*, *"Bb2 is the better option"*. Inside 10 cp the gap
     *   is the engine's own search noise, which is why `DeterministicCoach` names no alternative
     *   there, and on 4 of the 15 audited positions the move played actually scored higher than the
     *   one named. The audit's reviewer preferred the deterministic line on 22 of the 32 rows that
     *   did this and the model on none. Unlike the causal rule, a sentence naming both moves is
     *   still rejected: *"a3 gains space and opens lines, but Bb2 is the better option"* makes the
     *   claim whichever move it names first, and ranking them the other way is just as far inside
     *   the noise. Bare "strong" and "best" are not markers, because they describe the move played
     *   at least as often.
     * - **Calling it "the next move".** *"The next move c4 might be a better option"*: c4 was the
     *   engine's alternative to Bg2, from the position before it, never a follow-up. Any move class.
     */
    internal fun validateBetterMoveRanking(text: String, request: MoveCoachRequest): String? {
        val better = request.betterMoveDisplay?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val gradedWithinNoise = MoveCoachPromptBuilder.gradedWithinNoise(request.moveClassName)
        for (sentence in splitSentences(text)) {
            val lower = sentence.lowercase()
            if (!containsMoveToken(lower, better)) continue
            if (callsItTheNextMove(lower, better)) {
                return "calls the engine's alternative the next move, which it never was"
            }
            if (gradedWithinNoise && PREFERENCE_MARKERS.any { lower.contains(it) }) {
                return "ranks the engine's alternative against a move graded best, inside search noise"
            }
        }
        return null
    }

    /** Words that rank the engine's move above the one played. "prefer" covers "preferred". */
    private val PREFERENCE_MARKERS = listOf("better", "stronger", "prefer", "superior")

    /** What may sit between "next move" and the move it names: "the next move is c4". */
    private val NEXT_MOVE_LINKS = listOf(
        "is ", "was ", "should be ", "could be ", "would be ", "might be ", "will be ",
    )

    /** True when [lower] presents [better] as the move after this one: "the next move c4". */
    private fun callsItTheNextMove(lower: String, better: String): Boolean {
        val phrase = "next move"
        var index = lower.indexOf(phrase)
        while (index >= 0) {
            var rest = lower.substring(index + phrase.length).trimStart(' ', ',', ':')
            NEXT_MOVE_LINKS.firstOrNull { rest.startsWith(it) }?.let { rest = rest.substring(it.length) }
            val after = rest.getOrNull(better.length)
            if (rest.startsWith(better) && (after == null || !after.isLetterOrDigit())) return true
            index = lower.indexOf(phrase, index + 1)
        }
        return false
    }

    /**
     * Motifs that describe where pieces stand rather than what they attack. The prompt used to list
     * every motif under "Tactical features detected", and a model handed only `pawn-push` copied the
     * label back as a claim; the label is neutral now ([MoveCoachPromptBuilder.MOTIF_LABEL]), and
     * this rule stays for the model that reaches for "tactical" unprompted. Deliberately short:
     * `defends` and `threatens` are left out, so the rule fails open on anything a reader could
     * fairly call tactical, and a motif added to `MotifDetector` later never trips it.
     */
    private val POSITIONAL_MOTIFS = setOf(
        "pawn-push", "center-control", "develops", "castle-kingside", "castle-queenside", "king-safety",
    )

    /** Words that, just before "tactic", turn the claim into its denial: "no tactics here". */
    private val NEGATIONS = setOf("no", "not", "without", "nothing", "never")

    /**
     * Rejects calling the move tactical when every detected motif is positional.
     *
     * Verbatim from the 2026-12-12 audit, five times on two positions whose only motif was
     * `pawn-push`: *"The move is a pawn push with tactical features."* Conservative on purpose: it
     * needs facts to be present (no motifs means nothing to contradict), all of them on the
     * positional list, and an assertion rather than a denial — *"there is no tactic here"* is true
     * and passes.
     */
    internal fun validateTacticClaim(text: String, request: MoveCoachRequest): String? {
        if (request.motifs.isEmpty() || !request.motifs.all { it in POSITIONAL_MOTIFS }) return null
        val lower = text.lowercase()
        var index = lower.indexOf("tactic")
        while (index >= 0) {
            val precedingWords = words(lower.substring(0, index)).takeLast(3)
            val denied = precedingWords.any { it in NEGATIONS || it.endsWith("n't") }
            if (!denied) return "claims a tactic when every detected motif is positional"
            index = lower.indexOf("tactic", index + 1)
        }
        return null
    }

    /** Word stems that attribute a verdict to the engine: "by the engine", "the assessment says". */
    private val ENGINE_ATTRIBUTION_STEMS = listOf("engine", "assess", "stockfish", "computer", "evaluat", "consider")

    /** Whole words that do the same as [ENGINE_ATTRIBUTION_STEMS] but would over-match as stems. */
    private val ENGINE_ATTRIBUTION_WORDS = setOf("rated", "rates", "rate", "ranked", "ranks", "rank", "calls", "called")

    /** Words after "top" that make it a ranking: "the engine's top choice". */
    private val TOP_RANK_NOUNS = setOf("choice", "move", "pick", "option")

    /** Words just before "best" that make it something other than first place: "second-best". */
    private val NOT_FIRST_PLACE = setOf("second", "next", "third")

    /**
     * Rejects a sentence saying the engine ranked the move played first when the engine preferred
     * another move — any request that carries a [MoveCoachRequest.betterMoveDisplay].
     *
     * Found by the 2026-12-13 Gemini Nano audit
     * (`docs/benchmarks/on-device-ai/gemini-nano-coach-audit-2026-12.md`), where it was the only
     * thing two blind raters disagreed on: *"This move is considered the best by the engine."* about
     * g5, graded BEST, when the engine's search had ranked h3 first. One rater flagged it four times,
     * the other not at all, and the audit's verdict turned on it. It is the mirror of
     * [validateBetterMoveRanking]: inside 10 cp neither move can be called the engine's choice over
     * the other, and here the facts name the other move as its choice.
     *
     * The claim needs both halves in one sentence: a first-place word ("best", or "top" before
     * choice/move/pick/option) and an attribution to the engine or its assessment ("by the engine",
     * "according to the assessment", "considered", "rated"). A bare "it is the best move" passes:
     * it restates the BEST grade, which the panel already shows as "Best move". Also left alone:
     * a sentence naming the alternative ("the engine's best move was h3" is the fact), a denial
     * anywhere before the first-place word ("didn't rate it the best"), and anything short of first
     * place ("second-best", "one of the best").
     */
    internal fun validateEngineTopChoiceClaim(text: String, request: MoveCoachRequest): String? {
        val better = request.betterMoveDisplay?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        for (sentence in splitSentences(text)) {
            val lower = sentence.lowercase()
            if (containsMoveToken(lower, better)) continue
            val sentenceWords = words(lower)
            val attributed = sentenceWords.any { word ->
                word in ENGINE_ATTRIBUTION_WORDS || ENGINE_ATTRIBUTION_STEMS.any { word.startsWith(it) }
            }
            if (!attributed) continue
            for ((index, word) in sentenceWords.withIndex()) {
                val firstPlace = word == "best" ||
                    (word == "top" && sentenceWords.getOrNull(index + 1) in TOP_RANK_NOUNS)
                if (!firstPlace) continue
                val before = sentenceWords.subList(0, index)
                // Anywhere earlier in the sentence, so "the engine didn't rate it the best" passes.
                // That fails open on "isn't bad; the engine calls it the best", which is the safe side.
                val denied = before.any { it in NEGATIONS || it.endsWith("n't") }
                val notFirst = before.lastOrNull() in NOT_FIRST_PLACE || before.takeLast(3) == listOf("one", "of", "the")
                if (!denied && !notFirst) {
                    return "says the engine ranked the move first, when it preferred another move"
                }
            }
        }
        return null
    }

    /** "controls the center", "fight for central squares", "center control". */
    private val CENTER_CLAIM = Regex(
        """\b(?:control|fight|contest|claim|occup|dominat|target|pressur|seiz)\w*\s+(?:\w+\s+){0,3}cent(?:er|re|ral)\b""" +
            """|\bcent(?:er|re|ral)\s+control\b""",
    )

    /**
     * Directly before the claim, these turn it into losing the center: "weakens control of the
     * center", "gives up your control of the center". "Gives you control of the center" isn't one.
     */
    private val LOSS_BEFORE_CLAIM = Regex(
        """\b(?:(?:weaken|lose|losing|lost|reduc|surrender|relinquish|undermin)\w*|g[ia]v\w+\s+(?:up|away))\s+""" +
            """(?:(?:the|your|its|some|any|all)\s+)*$""",
    )

    /** Stems that, before the claim, say it didn't happen: "fails to control the center". */
    private val NOT_DONE_STEMS = listOf("fail", "instead", "rather")

    /** Words that start a new clause, so a denial before one doesn't reach past it. */
    private val CLAUSE_STARTS = setOf("because", "since", "and", "but", "which", "while", "though", "although")

    /** Ways to refer to the engine's move without naming it. */
    private val ALTERNATIVE_WORDS = setOf("alternative", "suggested", "preferred", "recommended")

    /**
     * Rejects a claim about the center that the facts contradict (#251).
     *
     * `MotifDetector` lists `center-control` whenever the moved piece stands on or covers d4, e4, d5
     * or e5, so its absence means the piece does neither. Verbatim from the December 2026 blind audit
     * (`docs/benchmarks/on-device-ai/move-coach-baseline-prompt-2026-12.md`), all three flagged:
     *
     * - *"g3 helps control the center and creates new possibilities for movement."* and *"g6 helps
     *   control the center"*: the only motif was `pawn-push`.
     * - *"c4 was not good because it creates a hanging piece and weakens control of the center."*:
     *   the reverse, about a move whose motifs do include `center-control`.
     *
     * Only what comes before the claim in its sentence decides whose claim it is, so "g3 helps control
     * the center, but e4 was stronger" is rejected and "e4 was stronger because it controls the center"
     * is left to [validateBetterMoveAttribution]. Also left alone: a claim about the opponent, a denial,
     * and any other mention of the center ("your king is still in the center").
     *
     * Skipped when the request carries no assessment, because then a missing motif means nothing.
     */
    internal fun validateCenterClaim(text: String, request: MoveCoachRequest): String? {
        if (request.moveClassName.isNullOrBlank() && request.motifs.isEmpty()) return null
        val controlsCenter = "center-control" in request.motifs
        val better = request.betterMoveDisplay?.trim()?.lowercase().orEmpty()
        for (sentence in splitSentences(text)) {
            val lower = sentence.lowercase()
            for (match in CENTER_CLAIM.findAll(lower)) {
                val before = lower.substring(0, match.range.first)
                val wordsBefore = words(before)
                if (containsMoveToken(before, better) || wordsBefore.any { it in ALTERNATIVE_WORDS }) continue
                if (OPPONENT_WORDS.any { before.contains(it) }) continue
                // In the claim's own clause only: "c4 was not good because it weakens control of the
                // center" doesn't deny the claim.
                val clause = wordsBefore.takeLastWhile { it !in CLAUSE_STARTS }
                val denied = clause.any { word ->
                    word in NEGATIONS || word.endsWith("n't") || NOT_DONE_STEMS.any { word.startsWith(it) }
                }
                if (denied) continue
                val lost = LOSS_BEFORE_CLAIM.containsMatchIn(before)
                if (controlsCenter && lost) return "unsupported claim: center control given up"
                if (!controlsCenter && !lost) return "unsupported claim: center control"
            }
        }
        return null
    }

    /**
     * The opponent as the one about to move: "lets the opponent", "allows them", "your opponent can".
     * Not "would" or "could": "your opponent would have less room with e4" is about the alternative.
     */
    private val OPPONENT_TO_PLAY = Regex(
        """\b(?:let|allow|giv|invit|enabl|permit)\w*\s+(?:(?:the|your)\s+)?(?:opponent|enemy|them)\b""" +
            """|\b(?:opponent|enemy|they)\s+(?:can|will)\b""",
    )

    /** Words that, right before a move, say it is being played: "with Qxd4", "to play Qxd4". */
    private val PLAYED_WITH = setOf("with", "play", "plays", "playing", "by", "via", "through", "using")

    /** Words between the opponent and the move that hand the move back to the player. */
    private val PLAYER_TO_PLAY_STEMS = listOf("instead", "unlike", "engine", "should", "avoid", "prevent", "stop")

    /**
     * Rejects reading the engine's better move as the opponent's reply (#251).
     *
     * [MoveCoachRequest.betterMoveDisplay] is what the player should have played. Verbatim from the
     * December 2026 blind audit, about a MISTAKE whose better move was `Qxd4`: *"c3 wasn't strong
     * enough because it lets the opponent seize control of the center with Qxd4."* It names both
     * moves, so [validateBetterMoveAttribution] lets it through.
     *
     * The opponent has to be the one playing it. Naming both is not enough, because "g3 lets the
     * opponent attack, and e4 was stronger" and "you could have pressured the opponent with Qxd4" are
     * fair. So the sentence must put the opponent on move, and then reach the better move through a
     * word that plays it, with nothing between them that gives the move back to the player.
     */
    internal fun validateBetterMoveAsReply(text: String, request: MoveCoachRequest): String? {
        val better = request.betterMoveDisplay?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        for (sentence in splitSentences(text)) {
            val lower = sentence.lowercase()
            if (!containsMoveToken(lower, better)) continue
            for (opponent in OPPONENT_TO_PLAY.findAll(lower)) {
                val rest = lower.substring(opponent.range.last + 1)
                if (!containsMoveToken(rest, better)) continue
                val between = words(rest.substringBefore(better))
                val playsIt = between.isEmpty() || between.last() in PLAYED_WITH
                val playersMove = between.any { word -> word == "you" || PLAYER_TO_PLAY_STEMS.any { word.startsWith(it) } }
                if (playsIt && !playersMove) return "reads the engine's better move as the opponent's reply"
            }
        }
        return null
    }

    /** Lowercase words, apostrophes kept so "isn't" stays one word, curly ones straightened. */
    private fun words(text: String): List<String> =
        text.lowercase().replace('’', '\'').split(Regex("[^a-z']+")).filter { it.isNotEmpty() }

    /**
     * True when [move] appears in [text] as a move rather than inside another word — "e4" must not
     * match "e4xd5" here, and "b4" must not match "b40". Plain scan rather than a regex, for the
     * same portability reason [normalize] documents.
     */
    private fun containsMoveToken(text: String, move: String): Boolean {
        if (move.isEmpty()) return false
        var index = text.indexOf(move)
        while (index >= 0) {
            val before = text.getOrNull(index - 1)
            val after = text.getOrNull(index + move.length)
            val boundedBefore = before == null || !before.isLetterOrDigit()
            val boundedAfter = after == null || !after.isLetterOrDigit()
            if (boundedBefore && boundedAfter) return true
            index = text.indexOf(move, index + 1)
        }
        return false
    }

    /**
     * Rejects an unsupported claim that the move opened a file.
     *
     * A move opens a file only by leaving it — a capture off the file, or a piece vacating it. A
     * pawn advancing *along* its own file does the opposite. Measured on-device: motifs said only
     * `pawn-push`, the move was `h3`, and the answer claimed *"h3 … opens up the h-file"*, which no
     * rule caught because no piece was named and no capture claimed. `hxg3` making the same claim is
     * supported and must keep passing.
     *
     * Only the claim's own file is checked; a claim naming no file is left alone.
     */
    internal fun validateFileClaim(text: String, request: MoveCoachRequest): String? {
        val lower = text.lowercase()
        val claimedFile = claimedOpenFile(lower) ?: return null
        val uci = request.moveUci.lowercase()
        if (uci.length < 4) return null
        val fromFile = uci[0]
        val toFile = uci[2]
        // Supported when the mover leaves the file it is claimed to open, or when the assessment
        // already reports material changing hands there.
        val leavesFile = fromFile == claimedFile && toFile != claimedFile
        val capturedOnIt = request.moveDisplay.contains("x") && toFile == claimedFile
        if (leavesFile || capturedOnIt) return null
        return "unsupported claim: opens the $claimedFile-file"
    }

    /** Words for a piece that can be taken for free. */
    private val WEAKNESS_WORDS = listOf("undefended", "unprotected", "hanging", "en prise", "loose piece")

    /** Ways a text names the other player. */
    private val OPPONENT_WORDS = listOf("opponent", "enemy", "their ", "theirs")

    /**
     * Rejects a weakness the facts assign to the player being handed to the opponent.
     *
     * `hangs-piece` always describes the mover's own piece — `MotifDetector` writes it as *"Your
     * pawn on f5 is attacked and nothing defends it."* Measured on-device: with exactly that in the
     * facts, the model wrote *"the move f5 is really strong because it creates a lot of problems for
     * your opponent, like an undefended pawn"*, turning the player's own hanging pawn into the
     * opponent's problem and the move into a good one. An LLM judge found it; no rule did, here or
     * in ferryman — a bag-of-concepts check sees `undefended` supplied and passes.
     *
     * The test is ownership, not co-occurrence: *"Your knight on f5 is undefended, which gives your
     * opponent a target"* names the opponent in the same sentence and is correct. So "your opponent"
     * is neutralised first, and what remains decides — a surviving "your" before the weakness word
     * means the player owns it, an opponent word before it means they do. Neither, and the sentence
     * is left alone; an ambiguous sentence is not worth a false rejection.
     *
     * Scoped to `hangs-piece` being in the facts, which is what makes it safe: when the assessment
     * says the *opponent* has something loose (`threatens`), talking about their weakness is right.
     */
    internal fun validateWeaknessOwner(text: String, request: MoveCoachRequest): String? {
        if ("hangs-piece" !in request.motifs) return null
        for (sentence in splitSentences(text)) {
            val lower = sentence.lowercase()
                .replace("your opponent", "the opponent")
                .replace("your enemy", "the enemy")
            val weaknessAt = WEAKNESS_WORDS.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: continue
            val before = lower.substring(0, weaknessAt)
            if (before.contains("your ") || before.contains("you ")) continue
            if (OPPONENT_WORDS.any { before.contains(it) }) {
                return "attributes your own hanging piece to the opponent"
            }
        }
        return null
    }

    /**
     * Rejects an unsupported claim that the move opened a named diagonal — `the a1-h8 diagonal`,
     * `the diagonal from f1 to a6`, or `the long diagonal`.
     *
     * Mirrors [validateFileClaim]: a move opens a diagonal only by vacating a square on it while
     * moving *off* it, or by capturing on it. A piece moving along the diagonal keeps it occupied,
     * and a move whose squares are not on it cannot open it. "The long diagonal" is ambiguous
     * between a1-h8 and h1-a8, so it passes if the move could have opened either. Claims naming no
     * specific diagonal ("opens a diagonal for the bishop") are left alone — nearly every pawn move
     * vacates *some* diagonal, so the rule could only be wrong there. Every claim in the text is
     * checked, not just the first.
     */
    internal fun validateDiagonalClaim(text: String, request: MoveCoachRequest): String? {
        val uci = request.moveUci.lowercase()
        if (uci.length < 4) return null
        val from = parseSquare(uci, 0) ?: return null
        val to = parseSquare(uci, 2) ?: return null
        val isCapture = request.moveDisplay.contains("x")
        for (claim in claimedOpenDiagonals(text.lowercase())) {
            val supported = claim.candidates.any { diagonal ->
                val leavesDiagonal = diagonal.contains(from) && !diagonal.contains(to)
                val capturedOnIt = isCapture && diagonal.contains(to)
                leavesDiagonal || capturedOnIt
            }
            if (!supported) return "unsupported claim: opens the ${claim.label} diagonal"
        }
        return null
    }

    /** A diagonal through [a] and [b] (0-based file, rank), which must share one. */
    private class Diagonal(private val a: Pair<Int, Int>, private val b: Pair<Int, Int>) {
        private val df = b.first - a.first
        private val dr = b.second - a.second

        val isDiagonal: Boolean
            get() = df != 0 && (if (df < 0) -df else df) == (if (dr < 0) -dr else dr)

        /** Whether [square] lies on the infinite line through [a] and [b]; on a board, the diagonal. */
        fun contains(square: Pair<Int, Int>): Boolean =
            df * (square.second - a.second) == dr * (square.first - a.first)
    }

    private class DiagonalClaim(val label: String, val candidates: List<Diagonal>)

    private fun parseSquare(text: String, offset: Int): Pair<Int, Int>? {
        if (offset + 1 >= text.length) return null
        val file = text[offset]
        val rank = text[offset + 1]
        if (file !in 'a'..'h' || rank !in '1'..'8') return null
        return (file - 'a') to (rank - '1')
    }

    private val OPEN_CLAIM_PREFIXES = listOf("opens the ", "opens up the ", "opening the ", "opened the ")

    /** The file letter in an "opens (up) the X-file" claim, or null when the text makes no such claim. */
    private fun claimedOpenFile(lower: String): Char? {
        for (opener in OPEN_CLAIM_PREFIXES) {
            var index = lower.indexOf(opener)
            while (index >= 0) {
                val rest = lower.substring(index + opener.length)
                if (rest.length >= 6 && rest[0] in 'a'..'h' && rest.startsWith("${rest[0]}-file")) {
                    return rest[0]
                }
                index = lower.indexOf(opener, index + 1)
            }
        }
        return null
    }

    private const val SQUARE = "([a-h][1-8])"
    private const val DASH = """\s*(?:-|–|—|to)\s*"""

    /**
     * "opens (up) the [long] a1-h8 diagonal", "opened the diagonal from f1 to a6", "opening the
     * long diagonal". Same verbs as [OPEN_CLAIM_PREFIXES], plus "opens a"/"opens up a".
     */
    private val DIAGONAL_CLAIM = Regex(
        """\b(?:opens|opened|opening)(?: up)? (?:the |a )?(?:long )?""" +
            """(?:$SQUARE$DASH$SQUARE[- ]diagonal|diagonal (?:from )?$SQUARE$DASH$SQUARE|(long) diagonal)""",
    )

    private val LONG_DIAGONALS = listOf(
        Diagonal(0 to 0, 7 to 7), // a1-h8
        Diagonal(7 to 0, 0 to 7), // h1-a8
    )

    private fun claimedOpenDiagonals(lower: String): List<DiagonalClaim> =
        DIAGONAL_CLAIM.findAll(lower).mapNotNull { match ->
            val g = match.groupValues
            when {
                g[5] == "long" -> DiagonalClaim("long", LONG_DIAGONALS)
                else -> {
                    val (s1, s2) = if (g[1].isNotEmpty()) g[1] to g[2] else g[3] to g[4]
                    val a = parseSquare(s1, 0) ?: return@mapNotNull null
                    val b = parseSquare(s2, 0) ?: return@mapNotNull null
                    // Two squares not sharing a diagonal are a typo or a different claim; leave it.
                    Diagonal(a, b).takeIf { it.isDiagonal }?.let { DiagonalClaim("$s1-$s2", listOf(it)) }
                }
            }
        }.toList()

    internal fun validatePieceType(text: String, request: MoveCoachRequest): String? {
        val allPieces = setOf("pawn", "pawns", "knight", "knights", "bishop", "bishops", "rook", "rooks", "queen", "queens", "king", "kings")
        val allowed = mutableSetOf<String>()

        fun addAllowed(moveStr: String) {
            val clean = moveStr.trim()
            if (clean.startsWith("O-O")) {
                allowed.addAll(listOf("king", "kings", "rook", "rooks"))
                return
            }
            val first = clean.firstOrNull { it.isLetter() }
            when (first) {
                'K' -> allowed.addAll(listOf("king", "kings"))
                'Q' -> allowed.addAll(listOf("queen", "queens"))
                'R' -> allowed.addAll(listOf("rook", "rooks"))
                'B' -> allowed.addAll(listOf("bishop", "bishops"))
                'N' -> allowed.addAll(listOf("knight", "knights"))
                in 'a'..'h' -> allowed.addAll(listOf("pawn", "pawns"))
            }
            if (clean.contains("=Q")) allowed.addAll(listOf("queen", "queens"))
            if (clean.contains("=R")) allowed.addAll(listOf("rook", "rooks"))
            if (clean.contains("=B")) allowed.addAll(listOf("bishop", "bishops"))
            if (clean.contains("=N")) allowed.addAll(listOf("knight", "knights"))
        }

        addAllowed(request.moveDisplay)
        request.betterMoveDisplay?.takeIf { it.isNotBlank() }?.let { addAllowed(it) }

        // Every piece the *prompt* names is fair game, not just the one that moved. The deterministic
        // line now says "Your bishop on b5 pins the knight on c6 against the king on e8", and a model
        // repeating those pieces is being faithful — under a mover-only rule it was rejected for
        // naming the knight it had just been told about. The same applies to a captured piece: with
        // "It takes the bishop on c4" in the facts, "it captures the bishop" is supported, and
        // without it that claim really is invented.
        val prose = (request.deterministicHeadline + " " + request.deterministicExplanation).lowercase()
        allPieces.forEach { if (containsWord(prose, it)) allowed.add(it) }

        for (piece in allPieces) {
            if (piece !in allowed && containsWord(text, piece)) {
                return "named a piece other than the one moved: $piece"
            }
        }
        return null
    }

    /**
     * The longest whole-sentence prefix of [text] that fits in [budget], or null if not even the
     * first sentence does.
     *
     * Null means the model produced one unbroken run-on longer than the whole panel budget, which is
     * degenerate output rather than a long answer — the deterministic line is genuinely better, so
     * that is the one case that still rejects.
     *
     * Cuts a prefix of the original string instead of splitting and rejoining. [deduplicateSentences]
     * documents why: a rejoin injects a space into "0.5" and "e.g.". For the same reason a period is
     * only a boundary when it is followed by whitespace or ends the text, and never when it follows
     * a digit — otherwise "1. e4" and "0.5" both read as sentence ends.
     */
    internal fun trimToBudget(text: String, budget: Int): String? {
        if (text.length <= budget) return text
        var cut = -1
        for (i in 0 until minOf(text.length, budget)) {
            val c = text[i]
            if (c != '.' && c != '!' && c != '?') continue
            if (c == '.' && i > 0 && text[i - 1].isDigit()) continue
            if (i < text.lastIndex && !text[i + 1].isWhitespace()) continue
            cut = i
        }
        if (cut < 0) return null
        return text.substring(0, cut + 1).trim()
    }

    /**
     * Words that carry an *explanation*, as opposed to naming what moved where.
     *
     * Deliberately excludes piece names and the bare positional nouns ("square", "file", "rank"):
     * "You played the knight to f3" contains a piece name and still tells the reader nothing they
     * did not just do themselves. Every entry here asserts something about the position.
     *
     * Erring toward rejection is correct while the fallback is the better writer. A model that
     * cannot clear this bar has not earned the panel, and `DeterministicCoach` will say something
     * specific in its place.
     */
    internal val CONCEPT_VOCAB = listOf(
        "develop", "center", "centre", "attack", "defend", "defence", "defense",
        "control", "threat", "pressure", "castle", "promot", "capture", "check",
        "space", "pin", "fork", "skewer", "battery", "open", "block", "trade",
        "material", "tempo", "safe", "weak", "strong", "activ", "cover", "support",
        "undefended", "hanging", "outpost", "initiative", "solid", "positional",
        "win", "chance", "better"
    )

    /**
     * Splits sentences character-by-character without regex lookbehinds for KMP / JS IR compatibility.
     */
    internal fun splitSentences(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val sentences = mutableListOf<String>()
        val sb = StringBuilder()
        for (char in text) {
            sb.append(char)
            if (char == '.' || char == '!' || char == '?') {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) sentences.add(s)
                sb.clear()
            }
        }
        val remainder = sb.toString().trim()
        if (remainder.isNotEmpty()) {
            sentences.add(remainder)
        }
        return sentences
    }

    /**
     * Deduplicates verbatim repeated sentences in place (B15).
     */
    internal fun deduplicateSentences(text: String): String {
        val sentences = splitSentences(text)
        if (sentences.size <= 1) return text
        val uniqueSentences = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (sentence in sentences) {
            val key = sentence.lowercase().filter { it.isLetterOrDigit() }
            if (key.isNotEmpty() && !seen.add(key)) {
                continue
            }
            uniqueSentences.add(sentence)
        }
        // Nothing was a duplicate, so return the input untouched rather than a split/rejoin of it.
        // splitSentences breaks on every '.', including ones inside "0.5" or "e.g.", and rejoining
        // with " " would inject a space there ("You are up 0. 5 pawns."). Only pay that risk when
        // there is actually a duplicate to drop.
        if (uniqueSentences.size == sentences.size) return text
        return uniqueSentences.joinToString(" ")
    }

    /**
     * Clean the model's few-shot echo before validating/displaying. Plain string ops, no regex,
     * so behavior is identical on every JVM/JS/Wasm/Native/Android runtime (and can't hit the ICU-vs-JVM regex divergence).
     */
    internal fun normalize(rawText: String): String {
        val cleanedText = stripThinkBlocks(rawText)
        val filteredLines = cleanedText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { unwrapQuotes(stripFewShotLabel(it)) }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .trim()
        
        return stripConversationalFiller(filteredLines)
    }

    private fun stripThinkBlocks(text: String): String {
        var result = text
        while (true) {
            val start = result.indexOf("<think>", ignoreCase = true)
            if (start == -1) break
            val end = result.indexOf("</think>", startIndex = start, ignoreCase = true)
            if (end != -1) {
                result = result.substring(0, start) + result.substring(end + 8)
            } else {
                result = result.substring(0, start)
                break
            }
        }
        return result
    }

    /**
     * Strips leading few-shot labels, repeatedly — a model that echoes "Good: Bad: …" needs more
     * than one pass, and restarting the scan after each hit means the labels are order-independent
     * rather than only stripping in list order.
     */
    private fun stripFewShotLabel(line: String): String {
        var result = line
        var strippedSomething = true
        while (strippedSomething) {
            strippedSomething = false
            for (label in FEW_SHOT_LABELS) {
                if (result.regionMatches(0, label, 0, label.length, ignoreCase = true)) {
                    result = result.substring(label.length).trim()
                    strippedSomething = true
                    break
                }
            }
        }
        return result
    }

    /**
     * Drops a leading conversational preamble ("Okay, here's the explanation:") so the answer
     * starts at the answer.
     *
     * No regex, deliberately — the same rule [normalize] documents. An inline `(?i)` flag in
     * particular does not survive the trip: Kotlin/JS lowers `Regex` onto JS `RegExp`, which has no
     * inline-flag syntax, so a pattern written that way throws on the target the React Native port
     * consumes. Prefix matching over a fixed list needs none of it.
     *
     * The preamble is only removed when what follows it is non-empty: a response that is *entirely*
     * filler should fail validation as blank rather than be silently emptied here.
     */
    private fun stripConversationalFiller(text: String): String {
        for (opener in CONVERSATIONAL_OPENERS) {
            if (!text.regionMatches(0, opener, 0, opener.length, ignoreCase = true)) continue
            // The preamble runs to the first sentence end; anything past that is the answer.
            val end = text.indexOfFirst { it in FILLER_TERMINATORS }
            if (end == -1 || end == text.lastIndex) return text
            // …but only while it is short enough to *be* a preamble. Unbounded, this rule deleted
            // the first sentence of 97 of 100 answers in the 2026-08-15 device run — a median 51%
            // of what the model wrote, and usually the half carrying the reason:
            //
            //   deleted: "Okay, so Nh3 isn't the strongest move here, as it reduces your chances…"
            //   shown:   "The engine thought e4 would have been a better choice instead…"
            //
            // A colon is exempt from the bound: a clause that ends in one is announcing an answer
            // rather than giving it, however long it runs.
            val announcing = text[end] == ':'
            if (announcing || end + 1 <= MAX_PREAMBLE_CHARS) {
                val remainder = text.substring(end + 1).trimStart()
                return if (remainder.isEmpty()) text else remainder
            }
            // Long enough to be a real sentence, so the opener is an interjection stuck on its
            // front. Drop the interjection and keep the sentence.
            return dropLeadingInterjection(text, opener)
        }
        return text
    }

    /**
     * Longest run that can still be a preamble rather than the answer.
     *
     * Calibrated against both sets: the preambles this is meant to catch are "Okay, here we go."
     * (17) and "Here's the explanation:" (23), while the shortest *content* sentence deleted in the
     * device run was 31 characters. 30 separates them with room on both sides.
     */
    private const val MAX_PREAMBLE_CHARS = 30

    /**
     * Drops a leading "Okay," / "Sure," from the front of a real sentence, keeping the sentence.
     *
     * Requires the comma: "Certainly the knight belongs on f3" opens with an adverb modifying the
     * claim, not with filler, and must survive untouched.
     *
     * Deliberately does **not** capitalise what follows. The next token is very often a move, and
     * SAN is case-sensitive — "f4" is a pawn push and "F4" is not notation at all.
     */
    private fun dropLeadingInterjection(text: String, opener: String): String {
        var index = opener.length
        if (!opener.endsWith(",")) {
            if (index < text.length && text[index] == ',') index++ else return text
        }
        while (index < text.length && text[index] == ' ') index++
        // The discourse "so" belongs to the filler, not to the sentence.
        if (text.regionMatches(index, "so ", 0, 3, ignoreCase = true)) index += 3
        val body = text.substring(index).trimStart()
        return if (body.isEmpty()) text else body
    }

    private fun unwrapQuotes(s: String): String =
        if (s.length >= 2 && s.first() == '"' && s.last() == '"') s.substring(1, s.length - 1).trim() else s

    /**
     * True if [text] reproduces the prompt's scaffolding — a style example or the generic filler
     * sentence — rather than describing the move. Compared on a letters-and-digits-only fingerprint
     * so punctuation, casing, and stray quoting don't let a copy slip through, and with `contains`
     * so a response that pads an echo with a few words is still caught.
     */
    private fun isEchoedScaffolding(text: String): Boolean {
        val fingerprint = fingerprintOf(text)
        if (fingerprint.isEmpty()) return false
        return SCAFFOLDING_FINGERPRINTS.any { fingerprint.contains(it) }
    }

    /**
     * True if [text] reproduces a line of the prompt it was given.
     *
     * The third time this model has answered by copying the nearest text in its context: first the
     * style examples, then the `Bad:` counter-example added to forbid them, then the JSON schema's
     * placeholder strings. Each time the copied thing was removed and it moved on to the next. With
     * all of those gone it started returning the *facts block* — verbatim, on-device:
     *
     *     The player just played hxg3. Engine assessment of that move: best. Tactical features
     *     detected: discovered attack, pin. Baseline explanation: "It pins a good piece against a
     *     more valuable one."
     *
     * [isEchoedScaffolding] did not catch it: that only knows the one filler sentence. Nothing
     * checked the far more basic property the comment above it already claims — *never show the
     * user the prompt back*.
     *
     * Lines are compared as fingerprints and derived from the builder, never hand-copied, so
     * rephrasing the prompt cannot leave this matching a line that no longer exists. Short lines are
     * skipped: a blank or a two-word line would match ordinary prose by accident.
     *
     * The `Baseline explanation:` line itself never matches an answer, because its label is part of
     * its fingerprint. Its *content* can, though, whenever the baseline is the win-chance sentence:
     * that sentence is also a fact line ("It drops your winning chances by 7%."), so an answer that
     * restates it is rejected here. On the iOS simulator bench, 98 of 99 echo rejections over two
     * runs matched the win-chance line, and none matched the baseline line
     * (`docs/benchmarks/on-device-ai/move-coach-baseline-prompt-2026-12.md`).
     */
    private fun isEchoedPrompt(text: String, request: MoveCoachRequest): Boolean {
        val fingerprint = fingerprintOf(text)
        if (fingerprint.isEmpty()) return false
        return MoveCoachPromptBuilder.userPrompt(request)
            .lineSequence()
            .map(::fingerprintOf)
            .filter { it.length >= MIN_ECHOED_LINE_CHARS }
            .any { fingerprint.contains(it) }
    }

    /** Below this a prompt line is too short to distinguish an echo from a coincidence. */
    private const val MIN_ECHOED_LINE_CHARS = 20

    private fun fingerprintOf(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    private val FEW_SHOT_LABELS = listOf(
        // Retained so responses shaped by the older Good:/Bad: prompt are still cleaned.
        "Good:",
        "Bad:",
    )

    /**
     * Openers a chat-tuned model uses before getting to the answer. Prefixes only — matching these
     * anywhere in the text would cut sentences out of the middle of a legitimate explanation.
     */
    private val CONVERSATIONAL_OPENERS = listOf(
        "okay", "ok,", "ok ", "sure", "certainly", "of course",
        "here is", "here's", "let me", "let's", "i understand",
    )

    /** What ends a preamble. A colon counts: "Here's the explanation:" is all preamble. */
    private const val FILLER_TERMINATORS = ".!?:\n"

    /** Fingerprints of every sentence the prompt shows the model. Derived, never hand-copied. */
    private val SCAFFOLDING_FINGERPRINTS: List<String> =
        listOf(MoveCoachPromptBuilder.GENERIC_FILLER)
            .map { it.lowercase().filter(Char::isLetterOrDigit) }
            .filter { it.isNotEmpty() }

    sealed interface Result {
        data class Valid(val text: String) : Result
        /**
         * [reason] is a *diagnostic*, not a routed [AiRoutePolicyDecider.FallbackReason]: it names
         * which rule the text broke ("forbidden phrase: …") for the log line. Every rejection maps
         * to the single product state [AiRoutePolicyDecider.FallbackReason.Validation] — the caller
         * decides that, not the validator.
         */
        data class Invalid(val reason: String) : Result
    }
}
