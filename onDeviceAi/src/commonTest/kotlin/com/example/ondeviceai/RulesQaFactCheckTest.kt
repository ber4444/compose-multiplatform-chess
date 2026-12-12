package com.example.ondeviceai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RulesQaFactCheckTest {

    private val allIds = GeneratedRulePassages.map { it.id }

    @Test
    fun `every rule names a passage that exists`() {
        RulesQaFactCheck.checks.forEach { check ->
            assertTrue(check.passageId in allIds, "no passage ${check.passageId} for '${check.rule}'")
        }
    }

    @Test
    fun `no rulebook passage contradicts any rule`() {
        // The floor the orchestrator falls back to is the passage itself, so a rule that rejected a
        // passage would reject the correct answer and its own fallback at once.
        GeneratedRulePassages.forEach { passage ->
            assertNull(
                RulesQaFactCheck.contradiction("${passage.title}. ${passage.text}", allIds)?.rule,
                passage.id,
            )
            assertIs<RulesQaResponseValidator.Result.Valid>(
                RulesQaResponseValidator.validate(RulesQaGrounding.composeFromPassages(listOf(passage)), allIds),
                passage.id,
            )
        }
    }

    @Test
    fun `clear contradictions of a given passage are rejected`() {
        val cases = listOf(
            "promotion" to "You cannot get a second queen unless your first one was captured.",
            "promotion" to "A pawn can only promote to a queen.",
            "promotion" to "Your pawn may promote to a king when it reaches the last rank.",
            "promotion" to "You may keep it as a pawn when it reaches the last rank.",
            "promotion" to "You get a new queen only if your original queen has been captured.",
            "initial-position" to "Each side starts with seven pawns and two rooks.",
            "initial-position" to "Black moves first.",
            "knight-movement" to "A knight cannot jump over other pieces.",
            "knight-movement" to "Knights move diagonally.",
            "pawn-movement" to "A pawn can move backwards to defend.",
            "pawn-movement" to "Pawns capture straight forward.",
            "bishop-movement" to "A bishop can change colour by moving.",
            "rook-movement" to "A rook may also move diagonally.",
            "king-movement" to "The king can move two squares in any direction.",
            "turn-order" to "Yes, you may pass your turn.",
            "castling-check" to "You can castle out of check if the squares are empty.",
            "castling-check" to "You cannot castle if your rook is attacked.",
            "castling-requirements" to "You can still castle after your king has moved.",
            "en-passant" to "You can capture en passant at any later time.",
            "stalemate" to "Stalemate is a win for the side that delivered it.",
            "checkmate" to "Checkmate is a draw.",
            "board-goal" to "You capture the king to win the game.",
            "capturing" to "You may capture your own piece.",
            "draw-repetition" to "The same position occurs twice and the game is drawn.",
            "draw-fifty-move" to "Under the forty-move rule either player may claim a draw.",
            "draw-fifty-move" to "After 30 moves without a capture or pawn move, you may claim a draw.",
            "draw-dead-position" to "Yes, players must agree to a draw even if there is no possible mate.",
            "draw-seventy-five-move" to "Under the seventy-five-move rule a player must claim the draw.",
            "draw-fivefold" to "After fivefold repetition a player must claim the draw.",
            "draw-agreement" to "A draw offer can be withdrawn at any time.",
        )
        cases.forEach { (id, answer) ->
            assertEquals(id, RulesQaFactCheck.contradiction(answer, listOf(id))?.passageId, answer)
        }
    }

    @Test
    fun `correct restatements, including negated ones, pass`() {
        val cases = listOf(
            "promotion" to "Yes. A pawn reaching the last rank can become a queen, rook, bishop or knight, even if you still have your queen.",
            "promotion" to "Promotion is not limited to pieces that were captured.",
            "promotion" to "You can have a second queen.",
            "initial-position" to "Each side starts with eight pawns, two rooks, two knights, two bishops, one queen and one king.",
            "initial-position" to "There are 16 pawns on the board at the start.",
            "knight-movement" to "A knight can jump over pieces.",
            "pawn-movement" to "A pawn can never move backwards. Pawns capture diagonally forward.",
            "pawn-movement" to "Pawns move straight forward but capture one square diagonally.",
            "king-movement" to "When castling, the king moves two squares toward the rook.",
            "turn-order" to "No player may pass a turn. Your pawn can pass the enemy pawn on the next file.",
            "castling-check" to "You cannot castle out of check, but an attacked rook does not stop castling.",
            "board-goal" to "Capturing the king is not a legal way to win; you win by checkmate.",
            "draw-fifty-move" to "After fifty moves each without a pawn move or capture, either player may claim a draw.",
            "draw-fifty-move" to "That is 100 moves without a capture or pawn move, counted in half-moves.",
            "draw-dead-position" to "No, you do not need to agree: if no checkmate is possible the game is drawn.",
            "draw-dead-position" to "Both players must agree to a draw while mate is still possible.",
            "draw-repetition" to "The same position must occur three times, not twice.",
            "stalemate" to "Stalemate is a draw, not a win.",
        )
        cases.forEach { (id, answer) ->
            assertNull(RulesQaFactCheck.contradiction(answer, listOf(id))?.rule, answer)
        }
    }

    @Test
    fun `only passages the model was given are checked`() {
        assertNull(RulesQaFactCheck.contradiction("Black moves first.", listOf("promotion")))
    }

    @Test
    fun `the validator refuses a cited answer that contradicts its passage`() {
        // The November device run's surviving wrong answer had the same shape: a citation of the
        // right passage over a claim that passage rules out.
        val result = RulesQaResponseValidator.validate(
            "No. You cannot have a second queen on the board. [promotion]",
            listOf("promotion", "initial-position"),
        )
        val invalid = assertIs<RulesQaResponseValidator.Result.Invalid>(result)
        assertTrue(invalid.reason.startsWith("contradicts [promotion]"), invalid.reason)
    }
}
