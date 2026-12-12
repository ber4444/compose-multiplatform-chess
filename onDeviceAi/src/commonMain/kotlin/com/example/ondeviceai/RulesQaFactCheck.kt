package com.example.ondeviceai

/**
 * Flags a Rules Q&A answer that plainly contradicts a bundled rulebook passage it was given.
 *
 * [RulesQaResponseValidator] used to check provenance only — an `[id]` citation or enough shared
 * words — so an answer could cite `promotion` while saying the opposite of it and still pass. The
 * November device run (`docs/benchmarks/on-device-ai/rules-qa-2026-11.md`) found four such answers,
 * every one validator-approved. This is the factual half: a table of statements each passage rules
 * out, matched against the answer.
 *
 * **Deliberately conservative.** A false rejection is cheap but not free: the orchestrator then
 * shows the retrieved passage itself ([RulesQaGrounding]), which is correct but less readable. So a
 * rule fires only on a *clear* contradiction of the passage's own words — a wrong count, a rule
 * stated as negated, a piece moving in a way the passage excludes — and never on omission, hedging
 * or a paraphrase. Positive claims ("a pawn can move backwards") are cancelled by a negation
 * shortly before them in the same sentence ("a pawn can never move backwards"), so restating the
 * rule correctly cannot trip its own check. [checks] holds every rule; `RulesQaFactCheckTest`
 * asserts every corpus passage passes against every rule, so a new rule cannot reject the rulebook.
 *
 * Checked against every passage the answer was *given*, not only the one it cites: the measured
 * "second queen" answer cited `initial-position` while `promotion` sat in its prompt, and a rule of
 * chess is not less true because the model cited a different one.
 */
internal object RulesQaFactCheck {

    /** One statement a passage rules out. */
    internal class Contradiction(
        val passageId: String,
        val rule: String,
        pattern: String,
        /** True when the pattern states a positive claim a preceding negation would cancel. */
        val negatable: Boolean = true,
        /** Only sentences containing one of these words are checked (null: every sentence). */
        val sentenceMustMention: Regex? = null,
        /** Sentences containing one of these words are skipped. */
        val sentenceMustNotMention: Regex? = null,
        /** For count rules: decides whether the matched number is acceptable. */
        val acceptNumber: ((Int, MatchResult) -> Boolean)? = null,
    ) {
        val regex = Regex(pattern)
    }

    /** The first contradiction of a passage in [retrievedPassageIds], or null. */
    fun contradiction(text: String, retrievedPassageIds: List<String>): Contradiction? {
        val ids = retrievedPassageIds.toSet()
        val normalized = text.replace('’', '\'').replace(CITATION_TAG, " ").lowercase()
        val sentences = SENTENCE_END.split(normalized).filter { it.isNotBlank() }
        return checks.firstOrNull { check ->
            check.passageId in ids && sentences.any { sentence -> contradicts(check, sentence) }
        }
    }

    private fun contradicts(check: Contradiction, sentence: String): Boolean {
        if (check.sentenceMustMention?.containsMatchIn(sentence) == false) return false
        if (check.sentenceMustNotMention?.containsMatchIn(sentence) == true) return false
        return check.regex.findAll(sentence).any { match ->
            val accepted = check.acceptNumber?.let { accept ->
                val number = parseNumber(match.groupValues[1]) ?: return@any false
                accept(number, match)
            } ?: false
            if (accepted) return@any false
            if (!check.negatable) return@any true
            // A negation just before the claim, or inside it ("…is not a legal way to win"), means
            // the sentence states the rule rather than breaking it.
            val window = sentence.substring((match.range.first - NEGATION_WINDOW).coerceAtLeast(0), match.range.first)
            !NEGATION.containsMatchIn(window) && !NEGATION.containsMatchIn(match.value)
        }
    }

    private const val NEGATION_WINDOW = 30
    private val CITATION_TAG = Regex("""\[[^\[\]]*\]""")
    private val SENTENCE_END = Regex("""[.!?;]+(?:\s+|$)|\n+""")
    private val NEGATION = Regex(
        """\b(?:not|never|cannot|can't|cant|no|isn't|aren't|doesn't|don't|won't|nor|neither)\b""",
    )
    private const val CANNOT = """(?:cannot|can't|can not|may not|must not|is not able to|isn't able to|are not able to|aren't able to|is unable to|are unable to|does not|doesn't|do not|don't)"""
    private const val CAN = """(?:can |may |is allowed to |are allowed to |is able to |are able to |will )?"""

    private val NUMBER_WORDS = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
    )
    private const val NUMBER = """(\d+|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|twenty|thirty|forty|fifty|sixty|seventy|seventy-five|eighty|ninety|hundred|a hundred|one hundred)"""

    private fun parseNumber(value: String): Int? = value.toIntOrNull()
        ?: NUMBER_WORDS.indexOf(value).takeIf { it >= 0 }
        ?: when (value) {
            "twenty" -> 20
            "thirty" -> 30
            "forty" -> 40
            "fifty" -> 50
            "sixty" -> 60
            "seventy" -> 70
            "seventy-five" -> 75
            "eighty" -> 80
            "ninety" -> 90
            "hundred", "a hundred", "one hundred" -> 100
            else -> null
        }

    /** Pieces each side starts with, from `initial-position`. A whole-board total (2×) is also true. */
    private val STARTING_COUNTS = mapOf(
        "pawn" to 8, "rook" to 2, "knight" to 2, "bishop" to 2, "queen" to 1, "king" to 1,
    )

    val checks: List<Contradiction> = listOf(
        Contradiction(
            "board-goal", "the king is never captured",
            """\b(?:captur\w*|tak\w*)\s+(?:the |their |your opponent's |the opposing |the enemy |the other )?king\b[^.]{0,30}\b(?:wins?|to win)\b""",
        ),
        Contradiction(
            "board-goal", "the king is never captured",
            """\bwin\w*\s+by\s+(?:captur\w*|taking)\s+(?:the |their |the opposing |the enemy )?king\b""",
        ),
        Contradiction(
            "initial-position", "each side starts with 8 pawns, 2 rooks, 2 knights, 2 bishops, 1 queen, 1 king",
            """\b$NUMBER\s+(pawn|rook|knight|bishop|queen|king)s?\b""",
            negatable = false,
            sentenceMustMention = Regex("""\b(?:start\w*|begin\w*|initial\w*|set ?up|setup)\b"""),
            sentenceMustNotMention = Regex("""\bpromot\w*"""),
            acceptNumber = { n, match ->
                val expected = STARTING_COUNTS.getValue(match.groupValues[2])
                n == expected || n == expected * 2
            },
        ),
        Contradiction(
            "initial-position", "white moves first",
            """\bblack\s+(?:moves|goes|plays|starts|always moves|always goes)\s+first\b""",
        ),
        Contradiction(
            "turn-order", "a player may not pass a turn",
            """\b(?:can|may|are allowed to|is allowed to)\s+(?:pass|skip)(?:\s+(?:a\s+|your\s+|their\s+|his\s+|her\s+|the\s+)?(?:turn|move)\b|\s*$)""",
        ),
        Contradiction(
            "king-movement", "a king moves one square",
            """\bking\s+${CAN}(?:only )?moves?\s+(?:up to\s+)?(?:two|three|any number of|several|many)\s+squares\b""",
            sentenceMustNotMention = Regex("""\bcastl\w*"""),
        ),
        Contradiction(
            "king-movement", "a king may not move onto an attacked square",
            """\bking\s+(?:can|may|is allowed to)\s+(?:move|step|go)\s+(?:in)?to\s+(?:check\b|(?:an?\s+)?(?:attacked|threatened)\s+square)""",
        ),
        Contradiction(
            "queen-movement", "a queen moves along unobstructed lines and does not jump",
            """\bqueens?\s+${CAN}(?:also )?(?:jumps?|leaps?|hops?)\b""",
        ),
        Contradiction(
            "rook-movement", "a rook moves along ranks and files only",
            """\brooks?\s+${CAN}(?:also )?moves?\s+diagonally\b""",
        ),
        Contradiction(
            "bishop-movement", "a bishop moves diagonally only",
            """\bbishops?\s+${CAN}(?:also )?moves?\s+(?:horizontally|vertically|straight|along (?:a |the )?(?:rank|file))""",
        ),
        Contradiction(
            "bishop-movement", "a bishop remains on the same color",
            """\bbishops?\s+(?:can|may|will|is able to)\s+(?:change|switch)\s+(?:square\s+)?colou?rs?\b""",
        ),
        Contradiction(
            "knight-movement", "a knight may jump over pieces",
            """\bknights?\s+$CANNOT\s+(?:jump|hop|leap)\b""",
            negatable = false,
        ),
        Contradiction(
            "knight-movement", "a knight moves in an L shape",
            """\bknights?\s+${CAN}(?:only )?moves?\s+(?:diagonally|in a straight line)\b""",
        ),
        Contradiction(
            "pawn-movement", "a pawn moves forward only",
            """\bpawns?\s+${CAN}(?:also )?(?:moves?|goes|go|step|steps)\s+backwards?\b""",
        ),
        Contradiction(
            "pawn-movement", "pawns capture diagonally forward",
            """\bpawns?\s+${CAN}(?:only )?(?:captures?|takes?)\s+(?:straight\s+)?(?:forward|ahead|straight)\b(?!\s*(?:and\s+|or\s+)?(?:one square\s+)?diagonal)""",
        ),
        Contradiction(
            "capturing", "a player may not capture a friendly piece",
            """\b(?:can|may|is allowed to|are allowed to)\s+capture\s+(?:(?:your|their|his|her|its)\s+own|a friendly|friendly)\s+(?:piece|pieces|pawn|pawns)\b""",
        ),
        Contradiction(
            "king-in-check", "check must be answered",
            """\b(?:can|may|is allowed to|are allowed to)\s+(?:ignore|leave)\s+(?:a\s+|the\s+)?(?:check\b|(?:your|their|his|her|the)\s+(?:own\s+)?king\s+in\s+check)""",
        ),
        Contradiction(
            "checkmate", "checkmate wins the game",
            """\bcheckmate\s+(?:is|counts as|results in|means|ends in)\s+(?:a\s+)?(?:draw|stalemate)\b""",
        ),
        Contradiction(
            "stalemate", "stalemate is a draw",
            """\bstalemate\s+(?:is|counts as|results in|means|ends in)\s+(?:a\s+)?(?:win|loss|victory|defeat)\b""",
        ),
        Contradiction(
            "castling-requirements", "the king and rook must not have moved",
            """\b(?:can|may)\s+(?:still\s+)?castle\s+(?:after|even if|even though|if|when)\s+(?:the\s+|your\s+|its\s+)?(?:king|rook)\s+(?:has|had|have)\s+(?:already\s+)?moved""",
        ),
        Contradiction(
            "castling-check", "castling is illegal while in check",
            """\b(?:can|may)\s+(?:still\s+)?castle\s+(?:out of|while in|when in|to get out of|to escape)\s+check\b""",
        ),
        Contradiction(
            "castling-check", "castling is illegal while in check",
            """\b(?:can|may)\s+(?:still\s+)?castle\s+(?:while|when|if|even if)\s+(?:the\s+|your\s+)?king\s+is\s+in\s+check\b""",
        ),
        Contradiction(
            "castling-check", "the king may not castle through or onto an attacked square",
            """\b(?:can|may)\s+(?:still\s+)?castle\s+(?:through|into|across|onto)\s+(?:check\b|(?:an?\s+)?(?:attacked|threatened)\b)""",
        ),
        Contradiction(
            "castling-check", "an attacked rook square does not prevent castling",
            """\b$CANNOT\s+castle\s+(?:if|when|while)\s+(?:the\s+|your\s+)?rook\s+(?:is|square is)\s+(?:attacked|under attack|threatened)""",
            negatable = false,
        ),
        Contradiction(
            "en-passant", "en passant is available only on the immediately following move",
            """\ben passant\b[^.]{0,60}\b(?:at any (?:later )?(?:time|point|move)|on any later move|any later move|on a later move|later in the game)""",
        ),
        Contradiction(
            "promotion", "promotion is not limited by previously captured pieces",
            """\b$CANNOT\s+(?:have|get|make|own|promote to|promote into)\s+(?:a\s+|an\s+)?(?:second|two|another|extra|more than one)\s+queens?\b""",
            negatable = false,
        ),
        Contradiction(
            "promotion", "a pawn may promote to a queen, rook, bishop or knight",
            """\b(?:only|can only|may only|must)\s+(?:be\s+)?(?:promote|promotes|promoted|become|becomes)\s+(?:to|into)?\s*(?:a\s+)?queen\b(?!\s*(?:,|or\b|and\b))""",
        ),
        Contradiction(
            "promotion", "a pawn may not promote to a king or stay a pawn",
            """\bpromot\w*\s+(?:to|into)\s+(?:a\s+|another\s+|an extra\s+)?(?:king|pawn)\b""",
        ),
        Contradiction(
            "promotion", "promotion is mandatory",
            """\b(?:can|may)\s+(?:stay|remain|keep it as|keep it)\s+(?:as\s+)?(?:a\s+)?pawn\b""",
            sentenceMustMention = Regex("""\b(?:promot\w*|last rank|farthest rank|eighth rank|end of the board)\b"""),
        ),
        Contradiction(
            "promotion", "promotion is not limited by previously captured pieces",
            """\b(?:only\s+(?:if|when|once|after)\b[^.]{0,40}\b(?:captured|lost|taken)\b|limited to\s+(?:the\s+)?(?:pieces?|ones?)\s+(?:that\s+)?(?:you've\s+|you have\s+|have\s+|has\s+|were\s+|was\s+)?(?:already\s+)?(?:been\s+)?(?:captured|lost))""",
            sentenceMustMention = Regex("""\b(?:promot\w*|queen)\b"""),
        ),
        Contradiction(
            "draw-agreement", "a draw offer cannot be withdrawn",
            """\bdraw offer\s+(?:can|may)\s+(?:be\s+)?(?:withdrawn|taken back|retracted|cancell?ed)\b""",
        ),
        Contradiction(
            "draw-repetition", "threefold repetition: the same position three times",
            """\b(?:twofold|two-fold|fourfold|four-fold)\s+repetition\b""",
        ),
        Contradiction(
            "draw-repetition", "threefold repetition: the same position three times",
            """\bsame position\s+(?:only\s+)?(?:occurs|appears|is repeated|repeats|happens|comes up|is reached)\s+(?:only\s+)?(?:twice|two times)\b""",
        ),
        Contradiction(
            "draw-fifty-move", "the fifty-move rule counts fifty moves by each player",
            """\b$NUMBER[- ]move rule\b""",
            negatable = false,
            acceptNumber = { n, _ -> n == 50 || n == 75 },
        ),
        Contradiction(
            "draw-fifty-move", "the fifty-move rule counts fifty moves by each player",
            """\b(?:after|for|of)\s+$NUMBER\s+(?:consecutive\s+)?moves\s+(?:each\s+|by each player\s+)?(?:without|with no)\s+(?:a\s+|any\s+)?(?:pawn|capture)""",
            negatable = false,
            // 100 is the same rule counted in half-moves; 75 is the automatic rule beside it.
            acceptNumber = { n, _ -> n == 50 || n == 75 || n == 100 || n == 150 },
        ),
        Contradiction(
            "draw-dead-position", "a dead position is drawn without any agreement",
            """\b(?:must|need to|needs to|have to|has to)\s+(?:both\s+)?agree\b""",
            sentenceMustMention = Regex("""\b(?:mate|checkmate|insufficient|dead position|only kings|two kings|king against king)\b"""),
            // "…must agree, even though mate is still possible" is draw by agreement, and correct.
            sentenceMustNotMention = Regex("""\b(?:still|is possible|remains possible)\b"""),
        ),
        Contradiction(
            "draw-seventy-five-move", "the seventy-five-move draw is automatic",
            """\b(?:seventy-five|75)[- ]move\b[^.]{0,50}\b(?:must|has to|have to|needs to|need to)\s+(?:be\s+)?claim\w*""",
        ),
        Contradiction(
            "draw-fivefold", "the fivefold-repetition draw is automatic",
            """\b(?:fivefold|five-fold)\b[^.]{0,50}\b(?:must|has to|have to|needs to|need to)\s+(?:be\s+)?claim\w*""",
        ),
    )
}
