package com.example.ondeviceai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MoveCoachResponseValidatorTest {

    private val request = MoveCoachRequest(
        moveUci = "g1f3",
        moveDisplay = "Nf3",
        deterministicHeadline = "Good — Nf3",
        deterministicExplanation = "You played Nf3. It develops a piece to an active square.",
        engineDifficultyName = "Medium",
    )

    @Test
    fun `accepts a short grounded response`() {
        val v = MoveCoachResponseValidator.validate(
            "Nf3 develops a knight and supports the centre.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
    }

    @Test
    fun `rejects empty response`() {
        val v = MoveCoachResponseValidator.validate("   ", request)
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertEquals("empty response", v.reason)
    }

    @Test
    fun `rejects an over-long response with no sentence boundary to trim at`() {
        // Was `rejects too-long response`, asserting "response exceeds ...". Length no longer
        // rejects on its own — it trims (see the trimming tests below), because it is a layout
        // constraint and not a quality judgement. This input still fails only because it is a single
        // 300-character run-on: there is no whole sentence to keep.
        // Carries a concept word so it reaches the length rule; without one it is now rejected
        // earlier, as a restatement, and this case would stop testing what it is named for.
        val long = "Nf3 develops " + "x".repeat(MoveCoachPromptBuilder.MAX_OUTPUT_CHARS)
        val v = MoveCoachResponseValidator.validate(long, request)
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue(v.reason.startsWith("no complete sentence fits"), v.reason)
    }

    @Test
    fun `rejects response with no chess relevance`() {
        // Text that mentions neither the move nor any chess vocabulary
        val v = MoveCoachResponseValidator.validate(
            "The weather is nice today.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
    }

    @Test
    fun `forbidden 'I think Stockfish' phrase is rejected`() {
        val v = MoveCoachResponseValidator.validate(
            "I think Stockfish chose Nf3 here.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue(v.reason.startsWith("forbidden phrase"))
    }

    @Test
    fun `forbidden 'probably depth' phrase is rejected`() {
        val v = MoveCoachResponseValidator.validate(
            "Nf3 - probably depth 30 was used.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
    }

    @Test
    fun `forbidden 'engine depth' phrase is rejected`() {
        val v = MoveCoachResponseValidator.validate(
            "Nf3, at engine depth 25, is strong.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
    }

    @Test
    fun `grounding tokens include both UCI squares and display text`() {
        val tokens = MoveCoachResponseValidator.groundingTokens(request)
        assertTrue(tokens.contains("g1f3"))
        assertTrue(tokens.contains("g1"))
        assertTrue(tokens.contains("f3"))
        assertTrue(tokens.contains("nf3"))
    }

    @Test
    fun `grounding tokens are lowercase`() {
        val tokens = MoveCoachResponseValidator.groundingTokens(
            request.copy(moveDisplay = "Nf3", moveUci = "G1F3")
        )
        assertTrue(tokens.all { it == it.lowercase() })
    }

    @Test
    fun `accepts response that mentions a UCI square`() {
        val v = MoveCoachResponseValidator.validate(
            "Moving the knight to f3 develops it.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
    }

    @Test
    fun `strips echoed Good- prefix and surrounding quotes`() {
        val v = MoveCoachResponseValidator.validate(
            "Good: \"Nf3 develops the knight and controls the center.\"",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
        assertEquals("Nf3 develops the knight and controls the center.", v.text)
    }

    @Test
    fun `joins multi-line labeled echo into clean prose`() {
        val v = MoveCoachResponseValidator.validate(
            "Good: \"Nf3 develops the knight.\"\nBad: \"It controls the center.\"",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
        assertEquals("Nf3 develops the knight. It controls the center.", v.text)
    }

    /**
     * `STYLE_EXAMPLES` no longer exists — the examples came out of the prompt precisely because the
     * model kept returning them. The filler survives as a validator rule rather than a prompt
     * counter-example, so it is what this case now pins.
     */
    @Test
    fun `rejects a verbatim echo of the generic filler`() {
        val v = MoveCoachResponseValidator.validate(
            MoveCoachPromptBuilder.GENERIC_FILLER,
            request.copy(moveUci = "b8c6", moveDisplay = "Nc6"),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue(v.reason.startsWith("echoed a prompt example"))
    }

    @Test
    fun `rejects the generic filler that used to be prompted as a Bad example`() {
        val v = MoveCoachResponseValidator.validate(
            MoveCoachPromptBuilder.GENERIC_FILLER,
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue(v.reason.startsWith("echoed a prompt example"))
    }

    @Test
    fun `rejects the labeled multi-sentence echo observed on-device`() {
        // Verbatim gemma3-270m output from a Galaxy Z Fold3 run: style example #1 plus the old
        // `Bad:` filler, both relabeled "Good:" — and neither about the move being explained.
        val v = MoveCoachResponseValidator.validate(
            "Good: \"Nf3 develops the knight and controls the central e5/d4 squares.\"\n" +
                "Good: \"This is a good move that improves the position.\"",
            request.copy(moveUci = "b8c6", moveDisplay = "Nc6"),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue(v.reason.startsWith("echoed a prompt example"))
    }

    @Test
    fun `accepts a genuine move-specific explanation`() {
        val v = MoveCoachResponseValidator.validate(
            "Nc6 develops the knight and puts pressure on the d4 square.",
            request.copy(moveUci = "b8c6", moveDisplay = "Nc6"),
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
        assertEquals("Nc6 develops the knight and puts pressure on the d4 square.", v.text)
    }

    @Test
    fun `prompt no longer teaches the generic filler as a Bad example`() {
        // The filler must exist only as a validator constraint, never as prompt text for a small
        // model to copy. Guards the regression that produced the on-device echo.
        val prompt = MoveCoachPromptBuilder.build(request).systemPrompt
        assertTrue(!prompt.contains(MoveCoachPromptBuilder.GENERIC_FILLER))
        assertTrue(!prompt.contains("Bad:"))
    }

    // Conversational-preamble stripping. Runs on every target — commonTest is the point: the
    // implementation is prefix matching precisely because a regex with an inline (?i) flag throws
    // on Kotlin/JS, and only a common test would catch that.

    @Test
    fun `strips a conversational preamble and keeps the answer`() {
        assertEquals(
            "Nf3 develops a piece toward the center.",
            MoveCoachResponseValidator.normalize("Okay, here we go. Nf3 develops a piece toward the center."),
        )
    }

    @Test
    fun `strips think blocks from the response`() {
        assertEquals(
            "Nf3 develops a piece toward the center.",
            MoveCoachResponseValidator.normalize("<think>Let me see. The user played Nf3.</think>Nf3 develops a piece toward the center."),
        )
    }

    @Test
    fun `strips unclosed think blocks from the response`() {
        assertEquals(
            "",
            MoveCoachResponseValidator.normalize("<think>Let me see. The user played Nf3."),
        )
    }

    @Test
    fun `strips a preamble that ends in a colon`() {
        assertEquals(
            "Nf3 develops a piece toward the center.",
            MoveCoachResponseValidator.normalize("Here's the explanation: Nf3 develops a piece toward the center."),
        )
    }

    @Test
    fun `preamble matching is case-insensitive`() {
        assertEquals(
            "Nf3 develops a piece toward the center.",
            MoveCoachResponseValidator.normalize("SURE! Nf3 develops a piece toward the center."),
        )
    }

    @Test
    fun `keeps text whose opening word merely resembles a preamble`() {
        // "Certainly" only opens a preamble when a preamble follows; here it opens the answer, and
        // eating everything to the first period would delete the whole first sentence.
        val text = "Certainly the knight belongs on f3."
        assertEquals(text, MoveCoachResponseValidator.normalize(text))
    }

    /**
     * The rule that deleted 97 of 100 answers' first sentence. Verbatim from the device run: the
     * opener is filler, the sentence after the comma is the answer, and running the preamble to the
     * first period took both.
     */
    @Test
    fun `keeps a real sentence that merely opens with an interjection`() {
        assertEquals(
            "f4 is considered the best move because it gains you more space. The engine liked it.",
            MoveCoachResponseValidator.normalize(
                "Okay, so f4 is considered the best move because it gains you more space. " +
                    "The engine liked it.",
            ),
        )
    }

    @Test
    fun `an announcing clause is still stripped however long it runs`() {
        assertEquals(
            "Nf3 develops a piece toward the center.",
            MoveCoachResponseValidator.normalize(
                "Okay, here is what I think about the move you just played: " +
                    "Nf3 develops a piece toward the center.",
            ),
        )
    }

    @Test
    fun `does not empty a response that is nothing but filler`() {
        // Better to hand the validator a blank-ish line it will reject than to silently produce "".
        val text = "Okay."
        assertEquals(text, MoveCoachResponseValidator.normalize(text))
    }

    @Test
    fun `strips stacked few-shot labels regardless of order`() {
        assertEquals(
            "Nf3 develops a piece.",
            MoveCoachResponseValidator.normalize("Bad: Good: Nf3 develops a piece."),
        )
    }

    @Test
    fun `leaves an unlabeled response unchanged`() {
        val v = MoveCoachResponseValidator.validate(
            "Nf3 develops the knight toward the center.",
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
        assertEquals("Nf3 develops the knight toward the center.", v.text)
    }

    @Test
    fun `deduplicates repeated sentence loop into valid response`() {
        val sentence = "Nf3 develops the knight toward the center."
        val repeatedText = "$sentence $sentence"
        val v = MoveCoachResponseValidator.validate(repeatedText, request)
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
        assertEquals(sentence, v.text)
    }

    @Test
    fun `leaves a decimal intact when nothing is duplicated`() {
        // splitSentences breaks on every '.', so a naive split/rejoin would emit "up 0. 5 pawns".
        // Non-duplicated text must come back byte-identical.
        val text = "e4 develops the pawn and leaves you up 0.5 pawns. Keep the initiative."
        val v = MoveCoachResponseValidator.validate(text, request.copy(moveDisplay = "e4"))
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
        assertEquals(text, v.text)
    }

    // --- length trims, it does not reject (measured: this was rejecting every on-device answer) ---

    @Test
    fun `an over-long but valid answer is trimmed to whole sentences rather than discarded`() {
        // The logged production case: gemma3-270m answered well and ran past 300 chars, so the user
        // got the template on every single move.
        val long = "Nf3 develops the knight toward the centre. " +
            "It eyes e5 and d4 and prepares to castle. ".repeat(6)
        val result = MoveCoachResponseValidator.validate(long, request)

        val valid = assertIs<MoveCoachResponseValidator.Result.Valid>(result)
        assertTrue(valid.text.length <= MoveCoachPromptBuilder.MAX_OUTPUT_CHARS, "was ${valid.text.length}")
        assertTrue(valid.text.startsWith("Nf3 develops the knight"), valid.text)
        assertTrue(valid.text.endsWith("."), "must end on a sentence boundary: ${valid.text}")
    }

    @Test
    fun `one unbroken run-on longer than the budget is still rejected`() {
        // Not a long answer — degenerate output. The deterministic line is genuinely better.
        val runOn = "the knight " + "and then and then ".repeat(40)
        assertIs<MoveCoachResponseValidator.Result.Invalid>(
            MoveCoachResponseValidator.validate(runOn, request),
        )
    }

    @Test
    fun `trimming does not cut inside a decimal or a move number`() {
        // splitSentences' documented hazard: "0.5" and "1. e4" both look like sentence ends.
        assertEquals("Up 0.5 pawns.", MoveCoachResponseValidator.trimToBudget("Up 0.5 pawns. More text here.", 14))
        assertEquals(null, MoveCoachResponseValidator.trimToBudget("1. e4 is a fine opening move", 10))
    }

    @Test
    fun `text already within budget is returned untouched`() {
        val fits = "Nf3 develops the knight."
        assertEquals(fits, MoveCoachResponseValidator.trimToBudget(fits, 300))
    }

    // --- prompt echo (the fourth thing this model has copied out of its own context) -------------

    @Test
    fun `rejects the verbatim prompt echo observed on-device`() {
        // Copied off the screen of a real game, both cases.
        val withMotifs = MoveCoachResponseValidator.validate(
            "The player just played hxg3. Engine assessment of that move: best. " +
                "Tactical features detected: discovered attack, pin. " +
                "Baseline explanation: \"It pins a good piece against a more valuable one.\"",
            request.copy(
                moveUci = "h4g3",
                moveDisplay = "hxg3",
                moveClassName = "BEST",
                motifs = listOf("discovered-attack", "pin"),
                deterministicExplanation = "It pins a good piece against a more valuable one.",
            ),
        )
        val invalid = assertIs<MoveCoachResponseValidator.Result.Invalid>(withMotifs)
        assertTrue(invalid.reason.startsWith("echoed the prompt"), invalid.reason)

        val withoutMotifs = MoveCoachResponseValidator.validate(
            "The player just played e3. Engine assessment of that move: best. " +
                "Baseline explanation: \"The position stays roughly balanced.\"",
            request.copy(
                moveUci = "e2e3",
                moveDisplay = "e3",
                moveClassName = "BEST",
                deterministicExplanation = "The position stays roughly balanced.",
            ),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(withoutMotifs)
    }

    @Test
    fun `a single echoed prompt line is enough to reject`() {
        // The model does not have to copy the whole block to have answered with it.
        val v = MoveCoachResponseValidator.validate(
            "Engine assessment of that move: best. So the knight is well placed.",
            request.copy(moveClassName = "BEST"),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
    }

    @Test
    fun `a real answer that happens to name the move is not an echo`() {
        // The guard must not fire on ordinary prose. "Nf3" and "develops" appear in the prompt too.
        val v = MoveCoachResponseValidator.validate(
            "Nf3 develops the knight and points at the centre.",
            request.copy(moveClassName = "BEST", motifs = listOf("develops")),
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
    }

    @Test
    fun `restating the baseline explanation is weak but not an echo`() {
        // The prompt line carries a "Baseline explanation:" label, so the fingerprints differ. A
        // model that paraphrases the floor has answered badly, not copied.
        val v = MoveCoachResponseValidator.validate(
            request.deterministicExplanation,
            request,
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(v)
    }

    // --- restatement: grounded, short, and worth nothing -----------------------------------------

    @Test
    fun `rejects a restatement of the move`() {
        // Reported on-device once the length rule stopped discarding everything: gemma3-270m answers
        // by naming the move back. Grounded, brief, not a forbidden phrase and not a verbatim prompt
        // line — so it passed, and an accepted restatement *replaces* a deterministic sentence that
        // names the pieces involved. Being wordy about nothing is worse than the template.
        for (restatement in listOf(
            "You played Nf3.",
            "The move is Nf3.",
            "Nf3.",
            "The player moved the knight to f3.",
        )) {
            val v = MoveCoachResponseValidator.validate(restatement, request)
            val invalid = assertIs<MoveCoachResponseValidator.Result.Invalid>(v, restatement)
            assertTrue(invalid.reason.startsWith("restates the move"), "$restatement -> ${invalid.reason}")
        }
    }

    @Test
    fun `a piece name alone is not an explanation`() {
        // "knight" was in the accepted vocabulary, so naming the piece counted as chess content.
        val v = MoveCoachResponseValidator.validate("This knight move is fine.", request)
        assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
    }

    @Test
    fun `keeps an answer that says why`() {
        // The bar must not reject real explanations; each of these clears it on one concept word.
        val requestsAndText = listOf(
            request to "Nf3 develops the knight.",
            request to "It covers e5 and keeps the centre.",
            request.copy(moveDisplay = "Bc4") to "That leaves the bishop undefended.",
            request.copy(moveDisplay = "Nf3+", motifs = listOf("check")) to "It gives check.",
        )
        for ((req, good) in requestsAndText) {
            assertIs<MoveCoachResponseValidator.Result.Valid>(
                MoveCoachResponseValidator.validate(good, req), good,
            )
        }
    }

    // --- faithfulness: the claims must be supported by the facts ---------------------------------

    @Test
    fun `rejects a claimed check the move did not give`() {
        val v = MoveCoachResponseValidator.validate(
            "Nf3 develops the knight and gives check.",
            request.copy(moveDisplay = "Nf3", motifs = emptyList()),
        )
        val invalid = assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue("check" in invalid.reason, invalid.reason)
    }

    @Test
    fun `accepts a claimed check when SAN says so`() {
        // Ground truth is the move itself: "+" is check, so the claim is supported.
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Nf3+ develops the knight and gives check.",
                request.copy(moveDisplay = "Nf3+"),
            ),
        )
    }

    @Test
    fun `rejects a claimed checkmate on a quiet move`() {
        assertIs<MoveCoachResponseValidator.Result.Invalid>(
            MoveCoachResponseValidator.validate(
                "That is checkmate and wins the game.",
                request.copy(moveDisplay = "Nf3", motifs = emptyList()),
            ),
        )
    }

    @Test
    fun `rejects a claimed capture that did not happen`() {
        // The exact shape the deterministic layer produces, asserted by a model about a quiet move.
        for (claim in listOf(
            "It captures the bishop and develops.",
            "It wins the pawn on g6 and opens the centre.",
            "It takes the rook, winning material.",
        )) {
            assertIs<MoveCoachResponseValidator.Result.Invalid>(
                MoveCoachResponseValidator.validate(claim, request.copy(moveDisplay = "Nf3", motifs = emptyList())),
                claim,
            )
        }
    }

    @Test
    fun `accepts a capture claim when SAN captured and the facts name the piece`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "It captures the bishop and keeps the centre.",
                request.copy(
                    moveDisplay = "Nxc4",
                    motifs = listOf("capture"),
                    deterministicExplanation = "It takes the bishop on c4.",
                ),
            ),
        )
    }

    @Test
    fun `naming a captured piece the facts never mentioned is still invented`() {
        // The model only sees the prompt. If the facts do not say what was taken, it cannot know.
        assertIs<MoveCoachResponseValidator.Result.Invalid>(
            MoveCoachResponseValidator.validate(
                "It captures the bishop and keeps the centre.",
                request.copy(moveDisplay = "Nxc4", motifs = listOf("capture")),
            ),
        )
    }

    @Test
    fun `takes space is not a capture claim`() {
        // "takes"/"take" as bare words rejected ordinary prose: takes space, takes control, takes aim.
        for (good in listOf(
            "The pawn takes space in the centre.",
            "It takes control of the long diagonal.",
        )) {
            assertIs<MoveCoachResponseValidator.Result.Valid>(
                MoveCoachResponseValidator.validate(good, request.copy(moveDisplay = "e4")), good,
            )
        }
    }

    // --- piece-type ------------------------------------------------------------------------------

    @Test
    fun `rejects naming a piece the move does not involve`() {
        val v = MoveCoachResponseValidator.validate(
            "The bishop develops toward the centre.",
            request.copy(moveDisplay = "Nf3", deterministicExplanation = "It develops a piece."),
        )
        val invalid = assertIs<MoveCoachResponseValidator.Result.Invalid>(v)
        assertTrue("bishop" in invalid.reason, invalid.reason)
    }

    @Test
    fun `accepts a piece the deterministic text already named`() {
        // The line now says "Your bishop on b5 pins the knight on c6", so a faithful answer may
        // repeat both. A rule allowing only the mover would reject a correct sentence.
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "The bishop pins the knight, so it cannot move.",
                request.copy(
                    moveDisplay = "Bb5",
                    deterministicExplanation = "Your bishop on b5 pins the knight on c6 against the king on e8.",
                ),
            ),
        )
    }

    @Test
    fun `a promotion may name both the pawn and what it became`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "The pawn becomes a queen and controls the board.",
                request.copy(moveDisplay = "e8=Q", motifs = listOf("promotion")),
            ),
        )
    }

    @Test
    fun `castling may name the king and rook`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "The king castles to safety and the rook activates.",
                request.copy(moveDisplay = "O-O", motifs = listOf("castle-kingside")),
            ),
        )
    }

    // The prompt supplies the engine's preferred move and never why it is preferred, so a reason
    // attached to it is invented. Verbatim from a nano-v3 run of 2026-08-15 (opening-001), where
    // `develops` described the move *played* and every other gate passed it.
    private val inaccuracy = request.copy(
        moveUci = "g1h3",
        moveDisplay = "Nh3",
        deterministicExplanation = "It drops your winning chances by 7%. e4 was stronger.",
        moveClassName = "INACCURACY",
        motifs = listOf("develops"),
        betterMoveDisplay = "e4",
    )

    @Test
    fun `rejects a reason attributed to the engine's preferred move`() {
        val result = MoveCoachResponseValidator.validate(
            "Nh3 isn't the strongest move here. The engine thought e4 would have been a better " +
                "choice instead, because it develops a piece.",
            inaccuracy,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(result)
    }

    @Test
    fun `naming the better move without explaining it stays valid`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Nh3 develops the knight, but it drops your winning chances by 7%. e4 was stronger.",
                inaccuracy,
            ),
        )
    }

    /** A sentence naming both moves may attach its reason to the one the user played. */
    @Test
    fun `a reason in a sentence naming both moves is allowed`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Nh3 is worth less than e4 here because it develops toward the rim.",
                inaccuracy,
            ),
        )
    }

    // A move opens a file by leaving it. Verbatim shape from the same run (opening-016): motifs
    // said only `pawn-push`, and no other rule could see the claim because no piece was named.
    @Test
    fun `rejects opening a file the move never left`() {
        val result = MoveCoachResponseValidator.validate(
            "h3 is a strong move. It opens up the h-file and gives your pieces room.",
            request.copy(moveUci = "h2h3", moveDisplay = "h3", motifs = listOf("pawn-push")),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(result)
    }

    @Test
    fun `a capture that leaves the file may claim to open it`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "hxg3 takes the pawn and opens the h-file.",
                request.copy(
                    moveUci = "h4g3",
                    moveDisplay = "hxg3",
                    motifs = listOf("capture"),
                ),
            ),
        )
    }

    // `hangs-piece` always describes the mover's own piece. Verbatim from the same run
    // (opening-019), where an LLM judge caught what no rule did.
    private val ownPieceHangs = request.copy(
        moveUci = "f7f5",
        moveDisplay = "f5",
        deterministicExplanation = "Your pawn on f5 is attacked and nothing defends it.",
        motifs = listOf("hangs-piece", "pawn-push", "center-control"),
    )

    @Test
    fun `rejects handing your own hanging piece to the opponent`() {
        val result = MoveCoachResponseValidator.validate(
            "f5 is really strong because it creates a lot of problems for your opponent, like an " +
                "undefended pawn and a challenge to control the center.",
            ownPieceHangs,
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(result)
    }

    @Test
    fun `naming the opponent alongside your own weakness stays valid`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Your pawn on f5 is undefended, which gives your opponent a target to aim at.",
                ownPieceHangs,
            ),
        )
    }

    /** Without the motif, the opponent's loose piece is a fair thing to talk about. */
    @Test
    fun `the rule does not fire when the facts do not say your piece hangs`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "It creates problems for your opponent, whose knight is now undefended.",
                request.copy(motifs = listOf("threatens")),
            ),
        )
    }

    @Test
    fun `a file claim about a move with no better move or capture is still checked`() {
        assertIs<MoveCoachResponseValidator.Result.Invalid>(
            MoveCoachResponseValidator.validate(
                "Nf3 develops the knight and opens the a-file.",
                request,
            ),
        )
    }

    @Test
    fun `rejects opening a named diagonal the move never left`() {
        val result = MoveCoachResponseValidator.validate(
            // No piece named: "for the bishop" would be rejected first, by validatePieceType.
            "h3 is a strong move that opens up the a1-h8 diagonal.",
            request.copy(moveUci = "h2h3", moveDisplay = "h3", motifs = listOf("pawn-push")),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(result)
        assertEquals("unsupported claim: opens the a1-h8 diagonal", result.reason)
    }

    @Test
    fun `rejects claiming a bishop moving along a diagonal opened it`() {
        val result = MoveCoachResponseValidator.validate(
            "Bc4 develops the bishop and opens the f1-a6 diagonal.",
            request.copy(moveUci = "f1c4", moveDisplay = "Bc4", motifs = listOf("develops")),
        )
        assertIs<MoveCoachResponseValidator.Result.Invalid>(result)
        assertEquals("unsupported claim: opens the f1-a6 diagonal", result.reason)
    }

    @Test
    fun `a move that vacates a square on a named diagonal may claim to open it`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "e4 takes space in the center and opens the f1-a6 diagonal.",
                request.copy(moveUci = "e2e4", moveDisplay = "e4", motifs = listOf("center-control")),
            ),
        )
    }

    private val g3 = request.copy(moveUci = "g2g3", moveDisplay = "g3", motifs = listOf("pawn-push"))
    private val e4 = request.copy(moveUci = "e2e4", moveDisplay = "e4", motifs = listOf("center-control"))

    @Test
    fun `diagonal claims are read in every phrasing the rule names`() {
        // g2 sits on h1-a8 and on f1-h3; e2 sits on neither.
        assertEquals(null, MoveCoachResponseValidator.validateDiagonalClaim("g3 opens the h1–a8 diagonal.", g3))
        assertEquals(null, MoveCoachResponseValidator.validateDiagonalClaim("g3 opened the diagonal from h1 to a8.", g3))
        assertEquals(null, MoveCoachResponseValidator.validateDiagonalClaim("g3 opens up the long h1-a8 diagonal.", g3))
        assertEquals(
            "unsupported claim: opens the h1-a8 diagonal",
            MoveCoachResponseValidator.validateDiagonalClaim("e4 opens the h1–a8 diagonal.", e4),
        )
        assertEquals(
            "unsupported claim: opens the h1-a8 diagonal",
            MoveCoachResponseValidator.validateDiagonalClaim("e4 opened the diagonal from h1 to a8.", e4),
        )
    }

    @Test
    fun `the long diagonal passes when the move could have opened either one`() {
        // g2 is on h1-a8; b2 is on a1-h8; e2 is on neither long diagonal.
        assertEquals(null, MoveCoachResponseValidator.validateDiagonalClaim("g3 opens the long diagonal.", g3))
        assertEquals(
            null,
            MoveCoachResponseValidator.validateDiagonalClaim(
                "b3 opens the long diagonal.",
                request.copy(moveUci = "b2b3", moveDisplay = "b3"),
            ),
        )
        assertEquals(
            "unsupported claim: opens the long diagonal",
            MoveCoachResponseValidator.validateDiagonalClaim("e4 opens the long diagonal for the bishop.", e4),
        )
    }

    @Test
    fun `a capture landing on the named diagonal may claim to open it`() {
        assertEquals(
            null,
            MoveCoachResponseValidator.validateDiagonalClaim(
                "dxc5 opens the a3-f8 diagonal.",
                request.copy(moveUci = "d4c5", moveDisplay = "dxc5"),
            ),
        )
    }

    @Test
    fun `every diagonal claim in the text is checked and not just the first`() {
        assertEquals(
            "unsupported claim: opens the a1-h8 diagonal",
            MoveCoachResponseValidator.validateDiagonalClaim(
                "g3 opens the h1-a8 diagonal and opens the a1-h8 diagonal.",
                g3,
            ),
        )
    }

    @Test
    fun `unnamed diagonals and squares that share no diagonal are left alone`() {
        assertEquals(null, MoveCoachResponseValidator.validateDiagonalClaim("e4 opens a diagonal for the bishop.", e4))
        assertEquals(null, MoveCoachResponseValidator.validateDiagonalClaim("e4 opens the a1-h7 diagonal.", e4))
    }

    // --- the move-class word must agree with the grade ---------------------------------------
    //
    // Verbatim answers from the December 2026 iOS simulator bench (Foundation Models, prompt C, run
    // 1), each flagged false in the blind audit and accepted by every other rule. Facts as recorded.
    // See docs/benchmarks/on-device-ai/move-coach-baseline-prompt-2026-12.md.

    private fun graded(
        uci: String,
        move: String,
        moveClass: String,
        explanation: String,
        motifs: List<String> = emptyList(),
        better: String? = null,
    ) = MoveCoachRequest(
        moveUci = uci,
        moveDisplay = move,
        deterministicHeadline = "",
        deterministicExplanation = explanation,
        engineDifficultyName = "Hard",
        moveClassName = moveClass,
        motifs = motifs,
        betterMoveDisplay = better,
    )

    private fun assertClassWordRejected(text: String, request: MoveCoachRequest) {
        val result = MoveCoachResponseValidator.validate(text, request)
        assertIs<MoveCoachResponseValidator.Result.Invalid>(result, "accepted: $text")
        assertTrue("move-class word" in result.reason, "rejected for another reason: ${result.reason}")
    }

    private val blunderG5 = graded(
        "g7g5", "g5", "BLUNDER",
        "Your pawn on g5 is attacked and nothing defends it. d5 would have been far better.",
        motifs = listOf("hangs-piece", "pawn-push"), better = "d5",
    )

    @Test
    fun `rejects calling a blunder a mistake`() {
        // opening-064, audit-027.
        assertClassWordRejected(
            "g5 was a mistake because the pawn is attacked and nothing is defending it. d5 would " +
                "have been a much stronger choice.",
            blunderG5,
        )
        // opening-058, audit-116.
        assertClassWordRejected(
            "Rh3 was a mistake because it significantly reduces your chances of winning. Nf3 would " +
                "have been much stronger instead.",
            graded(
                "h1h3", "Rh3", "BLUNDER",
                "It drops your winning chances by 26%. Nf3 would have been far better.",
                better = "Nf3",
            ),
        )
    }

    @Test
    fun `rejects calling an inaccuracy a mistake`() {
        // opening-068, audit-093.
        assertClassWordRejected(
            "g4 was a mistake because it reduces your chances of winning by six percent. e4 would " +
                "have been a better choice.",
            graded(
                "g2g4", "g4", "INACCURACY",
                "It drops your winning chances by 6%. e4 was stronger.",
                motifs = listOf("pawn-push"), better = "e4",
            ),
        )
    }

    @Test
    fun `rejects calling a mistake an inaccuracy and a good move a mistake`() {
        val mistake = graded(
            "b2b4", "b4", "MISTAKE",
            "It drops your winning chances by 12%. e4 was much stronger.",
            motifs = listOf("pawn-push"), better = "e4",
        )
        assertClassWordRejected("b4 was an inaccuracy because it lowers your chances of winning by 12%.", mistake)
        // opening-036, prompt C, both runs: a GOOD move called a mistake.
        assertClassWordRejected(
            "h5 was a mistake because it drops your winning chances by 3%.",
            graded(
                "h7h5", "h5", "GOOD", "It gains space and opens lines.",
                motifs = listOf("pawn-push"), better = "e5",
            ),
        )
    }

    @Test
    fun `rejects calling a best or excellent move bad or risky or weak`() {
        // opening-090, prompt B.
        assertClassWordRejected(
            "a6 is risky because it creates a pawn push that threatens something. d5 was the " +
                "preferred move, showing a stronger option.",
            graded(
                "a7a6", "a6", "BEST", "It gains space and opens lines.",
                motifs = listOf("pawn-push", "threatens"), better = "d5",
            ),
        )
        // opening-024, prompt B.
        assertClassWordRejected(
            "gxh5 is bad because it leaves a piece hanging and opens the possibility of a capture. " +
                "The engine found g5 as a better option instead.",
            graded(
                "g4h5", "gxh5", "BEST", "Your pawn on h5 is attacked and nothing defends it.",
                motifs = listOf("hangs-piece", "capture"), better = "g5",
            ),
        )
        // The shapes the model uses for an inaccuracy or a mistake, on an EXCELLENT move.
        val excellent = graded(
            "d2d4", "d4", "EXCELLENT", "It gains space and opens lines.",
            motifs = listOf("pawn-push", "center-control"), better = "Be2",
        )
        assertClassWordRejected("d4 was a weak move because it gives up control of the center.", excellent)
        assertClassWordRejected("It controls the center, which makes the move a bit risky.", excellent)
        assertClassWordRejected("It controls the center, but it was bad for your structure.", excellent)
    }

    @Test
    fun `a class word that matches the grade is accepted`() {
        // opening-006, prompt C, accepted on device and still accepted.
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "b4 was a mistake because it lowers your chances of winning by 12%. e4 looked much " +
                    "better according to the analysis.",
                graded(
                    "b2b4", "b4", "MISTAKE",
                    "It drops your winning chances by 12%. e4 was much stronger.",
                    motifs = listOf("pawn-push"), better = "e4",
                ),
            ),
        )
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "g5 was a blunder because the pawn is attacked and nothing is defending it.",
                blunderG5,
            ),
        )
    }

    /**
     * The false-positive side, which matters as much: a rejection replaces a true answer with the
     * template. Each of these uses a class or verdict word that is not a verdict on the played move.
     */
    @Test
    fun `class and verdict words that are not about the played move are left alone`() {
        val best = graded(
            "e2e4", "e4", "BEST", "It gains space and opens lines.",
            motifs = listOf("pawn-push", "center-control"), better = "d4",
        )
        val accepted = listOf(
            // Negated.
            "e4 was not a mistake; it takes space in the center.",
            "e4 wasn't bad at all, because it controls the center.",
            "e4 is not risky, since it takes space in the center.",
            // About something other than the move.
            "e4 controls the center, and the pawn on d5 is weak now.",
            "e4 takes space in the center and leaves your opponent with a bad structure.",
            "e4 takes space in the center. Your opponent's last move was a blunder.",
            // About the engine's move, in a sentence that does not name the played one.
            "e4 takes space in the center. d4 would have been a risky alternative.",
            // A possessive, not a copula.
            "e4 takes space in the center, and this move's weak point is the d4 square.",
        )
        for (text in accepted) {
            assertIs<MoveCoachResponseValidator.Result.Valid>(
                MoveCoachResponseValidator.validate(text, best),
                "rejected: $text",
            )
        }
    }

    @Test
    fun `no class in the facts means nothing to contradict`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Nf3 was a mistake because it gives up control of the center.",
                request,
            ),
        )
    }

    // Everything below is from the 2026-12-12 Foundation Models blind audit
    // (docs/benchmarks/on-device-ai/foundation-models-coach-audit-2026-12.md). Each fixture copies
    // its golden case from evals/golden/move-coach-facts-2026-12.json, and each answer is a
    // verbatim device answer from that run's results.jsonl. The reason is asserted, not just the
    // verdict, so an older rule cannot make a test pass on its behalf.

    private fun golden(
        uci: String,
        san: String,
        moveClass: String,
        motifs: List<String>,
        better: String?,
        winPercentLost: Double = 0.5,
        explanation: String = "It gains space and opens lines.",
    ) = request.copy(
        moveUci = uci,
        moveDisplay = san,
        deterministicHeadline = "Best move — pushes a pawn",
        deterministicExplanation = explanation,
        moveClassName = moveClass,
        motifs = motifs,
        winPercentLost = winPercentLost,
        betterMoveDisplay = better,
    )

    private fun reasonOf(text: String, request: MoveCoachRequest): String? =
        (MoveCoachResponseValidator.validate(text, request) as? MoveCoachResponseValidator.Result.Invalid)?.reason

    private val rankedInsideNoise =
        "ranks the engine's alternative against a move graded best, inside search noise"
    private val calledTheNextMove = "calls the engine's alternative the next move, which it never was"

    @Test
    fun `rejects calling the engine's alternative better on a move graded best`() {
        // opening-054: g6 was graded BEST and lost 0.0%.
        assertEquals(
            rankedInsideNoise,
            reasonOf(
                "g6 gains space and opens lines, which is why it was good. The engine found d5 as a better option.",
                golden("g7g6", "g6", "BEST", listOf("pawn-push"), better = "d5", winPercentLost = 0.0),
            ),
        )
    }

    @Test
    fun `rejects calling the engine's alternative preferred on a move graded best`() {
        // opening-033. "preferred" is the prompt's own word for it, and still the claim.
        assertEquals(
            rankedInsideNoise,
            reasonOf(
                "g5 was good because it gains space and opens lines. h3 was the preferred move.",
                golden("g4g5", "g5", "BEST", listOf("pawn-push"), better = "h3", winPercentLost = 0.36),
            ),
        )
    }

    /** Unlike the causal rule, naming the played move in the same sentence does not excuse it. */
    @Test
    fun `a sentence naming both moves is still rejected on a move graded best`() {
        // opening-077
        assertEquals(
            rankedInsideNoise,
            reasonOf(
                "a3 gains space and opens lines, but Bb2 is the better option. the pawn push defends.",
                golden("a2a3", "a3", "BEST", listOf("pawn-push", "defends"), better = "Bb2", winPercentLost = 0.73),
            ),
        )
        // opening-004
        assertEquals(
            rankedInsideNoise,
            reasonOf(
                "Nf6 brings the knight into play, which develops a piece and helps control the center. " +
                    "The suggested move g6 was seen as stronger, but Nf6 still creates immediate activity.",
                golden(
                    "g8f6", "Nf6", "BEST", listOf("develops", "center-control"), better = "g6",
                    winPercentLost = -0.37,
                    explanation = "It develops the knight to f6, bringing another piece into play.",
                ),
            ),
        )
    }

    @Test
    fun `every shape of the claim in the audit is rejected`() {
        val cases = listOf(
            // opening-002
            "f4 gains space and opens lines, which creates threats. The engine found d4 as a better option." to
                golden("f2f4", "f4", "BEST", listOf("pawn-push", "center-control", "threatens"), better = "d4"),
            // opening-024
            "gxh5 takes the pawn on h5. The engine found g5 as better." to
                golden(
                    "g4h5", "gxh5", "BEST", listOf("capture"), better = "g5",
                    explanation = "It takes the pawn on h5.",
                ),
            // opening-090
            "a6 gains space and opens lines, which creates a threat. The suggested move d5 was seen as stronger." to
                golden("a7a6", "a6", "BEST", listOf("pawn-push", "threatens"), better = "d5"),
            // opening-092
            "e3 gains space and opens lines, which is why it was good. Nf3 was the preferred move, showing a different path." to
                golden("e2e3", "e3", "BEST", listOf("pawn-push", "center-control"), better = "Nf3"),
        )
        for ((text, request) in cases) {
            assertEquals(rankedInsideNoise, reasonOf(text, request), text)
        }
    }

    /** BOOK sits inside the same 10 cp as BEST; DeterministicCoach is silent on both. */
    @Test
    fun `a book move is held to the same rule`() {
        assertEquals(
            rankedInsideNoise,
            reasonOf(
                "g6 gains space and opens lines, which is why it was good. The engine found d5 as a better option.",
                golden("g7g6", "g6", "BOOK", listOf("pawn-push"), better = "d5"),
            ),
        )
    }

    /** Outside the noise the engine's move really was better, and saying so is the fact. */
    @Test
    fun `calling the alternative better stays valid on a move that lost something`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "d5 gains space and opens lines. The engine found e5 as a better option.",
                golden("d7d5", "d5", "EXCELLENT", listOf("pawn-push", "center-control"), better = "e5", winPercentLost = 1.1),
            ),
        )
    }

    @Test
    fun `naming the alternative without ranking it stays valid on a move graded best`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "g6 gains space and opens lines; the engine also looked at d5.",
                golden("g7g6", "g6", "BEST", listOf("pawn-push"), better = "d5", winPercentLost = 0.0),
            ),
        )
    }

    // opening-022: c4 was the engine's alternative to Bg2 and scored worse, not a follow-up.
    private val bg2 = golden(
        "f1g2", "Bg2", "BEST", listOf("develops", "center-control"), better = "c4",
        winPercentLost = -0.88,
        explanation = "It develops the bishop to g2, bringing another piece into play.",
    )

    @Test
    fun `rejects calling the engine's alternative the next move`() {
        assertEquals(
            calledTheNextMove,
            reasonOf(
                "Bg2 brings the bishop into play, which develops a piece and helps control the center. " +
                    "The next move c4 might be a better option.",
                bg2,
            ),
        )
        // "strong" is not a ranking word, so only this rule sees the second run's wording.
        assertEquals(
            calledTheNextMove,
            reasonOf(
                "Bg2 brings the bishop into play, which helps develop the position. The next move c4 could be a strong option.",
                bg2,
            ),
        )
    }

    @Test
    fun `the next-move rule applies whatever the move's class`() {
        assertEquals(
            calledTheNextMove,
            reasonOf("Nh3 develops the knight. The next move e4 was stronger.", inaccuracy),
        )
        assertEquals(
            "calls the engine's alternative the next move, which it never was",
            MoveCoachResponseValidator.validateBetterMoveRanking("Your next move should be e4.", inaccuracy),
        )
    }

    @Test
    fun `a next move that is not the alternative is left alone`() {
        assertEquals(
            null,
            MoveCoachResponseValidator.validateBetterMoveRanking(
                "Nh3 develops the knight, and your next move can bring it back. e4 was stronger.",
                inaccuracy,
            ),
        )
    }

    // opening-076 and opening-088: the only motif was pawn-push, and the prompt then listed motifs
    // under "Tactical features detected", which the model copied back as a claim.
    private val b5 = golden("b4b5", "b5", "BEST", listOf("pawn-push"), better = null, winPercentLost = -0.18)
    private val tacticOnPositionalMotifs = "claims a tactic when every detected motif is positional"

    @Test
    fun `rejects a tactic claim when every motif is positional`() {
        assertEquals(
            tacticOnPositionalMotifs,
            reasonOf(
                "b5 was good because it gains space and opens lines. The move is a pawn push with tactical features.",
                b5,
            ),
        )
        // opening-063, which the ranking rule rejects first; this rule would catch it on its own.
        assertEquals(
            tacticOnPositionalMotifs,
            MoveCoachResponseValidator.validateTacticClaim(
                "e4 gains space and opens lines, which is why it was considered strong. " +
                    "e3 was seen as a better option based on the tactical features.",
                golden("e2e4", "e4", "BEST", listOf("pawn-push", "center-control"), better = "e3"),
            ),
        )
    }

    @Test
    fun `a tactic claim stays valid when the facts carry a tactical motif`() {
        // opening-008, verbatim: the pin is in the facts.
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Qh4# is good because it delivers checkmate, which ends the game. The move also includes a pin as a tactical feature.",
                golden(
                    "d8h4", "Qh4#", "BEST", listOf("checkmate", "pin"), better = null, winPercentLost = 0.0,
                    explanation = "It ends the game — that's checkmate.",
                ),
            ),
        )
        // threatens and defends are not on the positional list, so the rule fails open on them.
        assertEquals(
            null,
            MoveCoachResponseValidator.validateTacticClaim(
                "a6 sets up a tactical threat.",
                golden("a7a6", "a6", "BEST", listOf("pawn-push", "threatens"), better = "d5"),
            ),
        )
    }

    @Test
    fun `denying a tactic or having no motifs at all is not a claim`() {
        assertEquals(null, MoveCoachResponseValidator.validateTacticClaim("b5 gains space; there is no tactic here.", b5))
        assertEquals(null, MoveCoachResponseValidator.validateTacticClaim("b5 isn't a tactical move.", b5))
        assertEquals(
            null,
            MoveCoachResponseValidator.validateTacticClaim("b5 is a tactical move.", b5.copy(motifs = emptyList())),
        )
    }

    // opening-072: an EXCELLENT move that lost 1.1%, called good and then bad. #249's class-word
    // rule rejects it; pinned here with the verbatim audit answer.
    @Test
    fun `the audit's excellent move called bad is rejected by the class-word rule`() {
        assertEquals(
            "move-class word contradicts the assessment: 'bad' for excellent",
            reasonOf(
                "d5 gains space and opens lines, which is why it was good. It also drops your winning chances by 1%, which makes it bad.",
                golden("d7d5", "d5", "EXCELLENT", listOf("pawn-push", "center-control"), better = "e5", winPercentLost = 1.1),
            ),
        )
    }

    // The 2026-12-13 Gemini Nano audit: the one claim its two blind raters disagreed on.
    private val rankedFirst = "says the engine ranked the move first, when it preferred another move"
    private val nanoG3 = golden("g2g3", "g3", "BEST", listOf("pawn-push"), better = "Ra2", winPercentLost = -0.99)
    private val nanoGxh5 = golden(
        "g4h5", "gxh5", "BEST", listOf("capture"), better = "g5", winPercentLost = 0.63,
        explanation = "It takes the pawn on h5.",
    )
    private val nanoG5 = golden("g4g5", "g5", "BEST", listOf("pawn-push"), better = "h3", winPercentLost = 0.36)
    private val nanoH5 = golden("h7h5", "h5", "BEST", listOf("pawn-push"), better = "Nc6", winPercentLost = 0.52)

    @Test
    fun `rejects saying the engine ranked the move first when the facts name its alternative`() {
        val cases = listOf(
            // Gemini Nano, the four flagged rows (opening-033) and the other shown shapes
            "Playing g5 is a pawn push that gains space and opens lines. This move is considered the best by the engine." to nanoG5,
            "That move is good because it captures the pawn on h5. It is the best move according to the engine assessment." to nanoGxh5,
            "That move captures a pawn on h5. It is considered the best move by the engine." to nanoGxh5,
            "That move is a pawn push that gains space and opens lines. This is why the engine considers it the best move." to nanoH5,
            // Foundation Models, the 2026-12-12 run that passed its audit
            "g3 is a pawn push that gains space and opens lines. That is why it was considered the best move." to nanoG3,
            "gxh5 takes the pawn on h5. That capture was the best move according to the engine." to nanoGxh5,
            "gxh5 takes the pawn on h5. That makes it a capture, and the assessment says it is the best move." to nanoGxh5,
            "h5 is a pawn push that gains space and opens lines. Since the engine calls it best, it shows strong potential." to nanoH5,
            "h5 is a pawn push that gains space and opens lines. Since it was assessed as best, it shows strong potential." to nanoH5,
        )
        for ((text, request) in cases) {
            assertEquals(rankedFirst, reasonOf(text, request), text)
        }
    }

    @Test
    fun `a top choice is the same claim as best`() {
        assertEquals(
            rankedFirst,
            MoveCoachResponseValidator.validateEngineTopChoiceClaim(
                "g5 gains space. It was the top choice according to the assessment.",
                nanoG5,
            ),
        )
    }

    // opening-051, Gemini Nano: no alternative in the facts, so nothing contradicts the claim.
    @Test
    fun `the claim stays valid when the facts name no alternative`() {
        assertIs<MoveCoachResponseValidator.Result.Valid>(
            MoveCoachResponseValidator.validate(
                "Nh4 is a solid, positional move. It is considered the best move by the engine.",
                golden(
                    "f3h4", "Nh4", "BEST", emptyList(), better = null, winPercentLost = 0.74,
                    explanation = "It is a solid, positional move.",
                ),
            ),
        )
    }

    @Test
    fun `restating the grade or naming the alternative or a denial or second place is not the claim`() {
        val notTheClaim = listOf(
            // The grade itself; the panel's headline already says "Best move".
            "g5 gains space and opens lines. It is the best move.",
            // The fact, stated: the engine's first choice was the alternative.
            "g5 gains space. The engine's best move was h3.",
            "g5 gains space. It is not the best move according to the engine.",
            "g5 gains space. The engine didn't rate it the best.",
            "g5 gains space. It was one of the best moves according to the engine.",
            "g5 gains space. The engine rated it second-best.",
        )
        for (text in notTheClaim) {
            assertEquals(null, MoveCoachResponseValidator.validateEngineTopChoiceClaim(text, nanoG5), text)
        }
    }

    // #251: the December 2026 baseline-prompt audit's three flagged claims, verbatim (prompt C), and
    // the related one it named (prompt B). Facts as recorded in the runs, except that g3 has its
    // 2026-12 grade: the runs had it as BEST, where the ranking rule rejects the answer first.
    private val unsupportedCenter = "unsupported claim: center control"
    private val centerGivenUp = "unsupported claim: center control given up"
    private val readAsReply = "reads the engine's better move as the opponent's reply"
    private val g3Excellent = golden("g2g3", "g3", "EXCELLENT", listOf("pawn-push"), better = "e4", winPercentLost = 1.2)
    private val g6Best = golden("g7g6", "g6", "BEST", listOf("pawn-push"), better = null, winPercentLost = -0.2)
    private val c4Inaccuracy = golden(
        "c2c4", "c4", "INACCURACY", listOf("hangs-piece", "pawn-push", "center-control"), better = "d4",
        winPercentLost = 6.5, explanation = "Your pawn on c4 is attacked and nothing defends it. d4 was stronger.",
    )
    private val c3Mistake = golden(
        "c2c3", "c3", "MISTAKE", listOf("pawn-push", "center-control", "threatens"), better = "Qxd4",
        winPercentLost = 12.8, explanation = "It drops your winning chances by 13%. Qxd4 was much stronger.",
    )

    @Test
    fun `rejects a claim about the center that the facts contradict`() {
        val cases = listOf(
            // opening-038
            Triple(
                "g3 helps control the center and creates new possibilities for movement. The suggested alternative e4 was seen as stronger, but g3 still sets a solid foundation.",
                g3Excellent, unsupportedCenter,
            ),
            // opening-054
            Triple(
                "g6 helps control the center and creates new pathways for your pieces. The pawn push here stands out as the strongest choice right now.",
                g6Best, unsupportedCenter,
            ),
            // opening-034: this move does cover the center, and the answer says it lost it.
            Triple(
                "c4 was not good because it creates a hanging piece and weakens control of the center. The preferred move d4 would have preserved more chances.",
                c4Inaccuracy, centerGivenUp,
            ),
        )
        for ((text, request, reason) in cases) {
            assertEquals(reason, reasonOf(text, request), text)
        }
    }

    @Test
    fun `other ways to claim the center are the same claim`() {
        for (text in listOf(
            "g3 fights for the center.",
            "It controls key central squares.",
            "g3 helps with center control.",
            "g3 puts pressure on the centre.",
            "g3 gives you control of the center.",
            // A denial in another clause isn't about the claim.
            "g3 isn't flashy but it helps control the center.",
            // What follows the claim doesn't change whose it is.
            "g3 helps control the center, but e4 was stronger.",
        )) {
            assertEquals(unsupportedCenter, MoveCoachResponseValidator.validateCenterClaim(text, g3Excellent), text)
        }
        for (text in listOf("c4 loses control of the center.", "c4 gives up some control of the centre.")) {
            assertEquals(centerGivenUp, MoveCoachResponseValidator.validateCenterClaim(text, c4Inaccuracy), text)
        }
    }

    @Test
    fun `a center claim the facts support or that isn't about the move is left alone`() {
        val supported = listOf(
            "c4 helps control the center.",
            "c4 gives you control of the center.",
            "c4 reduces tension and controls the center.",
            "c4 doesn't weaken control of the center.",
        )
        for (text in supported) {
            assertEquals(null, MoveCoachResponseValidator.validateCenterClaim(text, c4Inaccuracy), text)
        }
        val notAboutTheMove = listOf(
            // The better move and the opponent are other rules' jobs.
            "e4 was stronger because it controls the center.",
            "g3 gains space, but the preferred move controls the center.",
            "g3 lets your opponent control the center.",
            // Denials, and the center mentioned without claiming it.
            "g3 does not control the center.",
            "g3 fails to control the center.",
            "g3 gains space while your king is still in the center.",
        )
        for (text in notAboutTheMove) {
            assertEquals(null, MoveCoachResponseValidator.validateCenterClaim(text, g3Excellent), text)
        }
        // With no assessment, a motif that isn't listed says nothing.
        val noFacts = g3Excellent.copy(moveClassName = null, motifs = emptyList())
        assertEquals(null, MoveCoachResponseValidator.validateCenterClaim("g3 controls the center.", noFacts))
    }

    @Test
    fun `rejects the engine's better move read as the opponent's reply`() {
        // opening-027
        assertEquals(
            readAsReply,
            reasonOf(
                "c3 wasn't strong enough because it lets the opponent seize control of the center with Qxd4. That move cuts your chances significantly.",
                c3Mistake,
            ),
        )
        for (text in listOf(
            "c3 allows your opponent to play Qxd4.",
            "c3 gives them Qxd4.",
            "After c3 your opponent can win a pawn with Qxd4.",
        )) {
            assertEquals(readAsReply, MoveCoachResponseValidator.validateBetterMoveAsReply(text, c3Mistake), text)
        }
    }

    @Test
    fun `naming the better move and the opponent is fine when the opponent isn't playing it`() {
        for (text in listOf(
            "c3 lets the opponent attack, and Qxd4 was stronger.",
            "You could have pressured the opponent with Qxd4.",
            "Your opponent would have less room with Qxd4.",
            "c3 lets the opponent equalize, which you could have avoided with Qxd4.",
            "c3 lets the opponent develop instead of facing threats by Qxd4.",
            "Qxd4 was stronger. c3 lets the opponent seize the center.",
        )) {
            assertEquals(null, MoveCoachResponseValidator.validateBetterMoveAsReply(text, c3Mistake), text)
        }
        assertEquals(
            null,
            MoveCoachResponseValidator.validateBetterMoveAsReply(
                "c3 lets the opponent play Qxd4.", c3Mistake.copy(betterMoveDisplay = null),
            ),
        )
    }
}
