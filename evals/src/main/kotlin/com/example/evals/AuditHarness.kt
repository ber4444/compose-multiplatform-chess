package com.example.evals

import com.example.ondeviceai.MoveCoachResponseValidator
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDate
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * Layer 4 blind pairwise preference + semantic-hallucination audit, reviewed by Claude.
 *
 * Validators catch claims a fact table rules out; they cannot say whether an answer is *useful*,
 * or catch a contradiction nobody wrote a rule for (a motif reattached to the better move, a Game
 * Summary that narrates the wrong ply). Those need a reader. The reader is Claude, working from the
 * sheet and [AuditHarness.RUBRIC] alone: the owner does not hand-audit, so Claude's review is the
 * ship gate, and the reviewer must not be the model under test. This turns a recorded run into a
 * blinded `n = 100` review sheet — model text against the deterministic baseline the product would
 * otherwise show, sides randomised, no model name in the sheet — and scores the filled-in sheet
 * against an explicit ship bar ([AuditReport.verdict]).
 *
 * Pairs come from [AuditCandidates]: the Move Coach, Game Summary and Rules Q&A device runs, or a
 * generic pairs JSONL (which `:evals:run` writes for the opening explainer's `LlmComposer` against
 * `TemplateComposer` when a provider key is set).
 *
 *     ./gradlew :evals:exportAuditPack -Pfile=../build/bench/results.jsonl [-Psurface=coach] [-Pn=100]
 *     # Claude fills in build/audit/audit-review.jsonl following build/audit/audit-rubric.md
 *     ./gradlew :evals:scoreAudit [-Precord=true]
 */

/** One pair a reviewer may be shown: what the model wrote, and what the product shows without it. */
@Serializable
data class AuditCandidate(
    val caseId: String,
    val surface: String,
    val modelText: String,
    val baselineText: String,
    /** The deterministic layer the model is compared against, e.g. `DeterministicCoach`. */
    val baselineName: String,
    val modelIdentifier: String = "",
    /** What a reviewer needs to judge truth: the move, its class, the facts. Never the source. */
    val context: Map<String, String> = emptyMap(),
)

/** A row of the blinded sheet. Reviewers fill in the last five fields and nothing else. */
@Serializable
data class AuditReviewEntry(
    val auditId: String,
    val caseId: String,
    val surface: String,
    val context: Map<String, String> = emptyMap(),
    val optionA: String,
    val optionB: String,
    /** `A`, `B` or `TIE`; empty while unreviewed. */
    val preferred: String = "",
    /** The option states something the context contradicts or does not support. */
    val hallucinationA: Boolean = false,
    val hallucinationB: Boolean = false,
    val notes: String = "",
    /** Who reviewed the row: the reviewing model's id, e.g. `claude-opus-5-5`. */
    val reviewer: String = "",
)

enum class AuditSource { MODEL, BASELINE }

@Serializable
data class AuditKeyEntry(
    val auditId: String,
    val caseId: String,
    val optionASource: AuditSource,
    val optionBSource: AuditSource,
    val modelIdentifier: String = "",
    val baselineName: String = "",
)

/** The unblinding key plus how the sample was drawn, so a later reader can reproduce it. */
@Serializable
data class AuditKey(
    val surface: String,
    val source: String,
    val seed: Long,
    val eligible: Int,
    /** Candidates the loader dropped because the product would have shown the baseline anyway. */
    val excluded: Int,
    val entries: List<AuditKeyEntry>,
)

data class AuditPack(
    val reviewEntries: List<AuditReviewEntry>,
    val key: AuditKey,
) {
    val keyEntries: List<AuditKeyEntry> get() = key.entries
}

enum class AuditVerdict { PASS, FAIL, INCOMPLETE }

data class AuditReport(
    val totalPairs: Int,
    val reviewed: Int,
    val unscored: Int,
    val modelWins: Int,
    val baselineWins: Int,
    val ties: Int,
    val modelHallucinations: Int,
    val baselineHallucinations: Int,
    val notedRows: List<String>,
    /** The distinct `reviewer` values on the reviewed rows, so a verdict always says who gave it. */
    val reviewers: List<String> = emptyList(),
    /** Reviewed pairs below which no verdict is given. */
    val minReviewed: Int = AuditHarness.AUDIT_SAMPLE_SIZE,
) {
    val decidedPairs: Int get() = modelWins + baselineWins
    val modelPreferenceOverDecided: Double?
        get() = if (decidedPairs == 0) null else modelWins.toDouble() / decidedPairs
    val modelHallucinationRate: Double?
        get() = if (reviewed == 0) null else modelHallucinations.toDouble() / reviewed
    val baselineHallucinationRate: Double?
        get() = if (reviewed == 0) null else baselineHallucinations.toDouble() / reviewed

    /**
     * The ship bar: reviewers prefer the model on more than half the pairs they decided, **and** the
     * model is flagged for hallucination no more often than the baseline. Ties count toward neither
     * side of the preference. Fewer than [minReviewed] reviewed pairs is INCOMPLETE, never PASS — a
     * 2-for-2 audit is not evidence.
     */
    val verdict: AuditVerdict
        get() {
            if (reviewed < minReviewed) return AuditVerdict.INCOMPLETE
            val pref = modelPreferenceOverDecided ?: return AuditVerdict.FAIL
            val modelHall = modelHallucinationRate ?: return AuditVerdict.FAIL
            val baseHall = baselineHallucinationRate ?: return AuditVerdict.FAIL
            return if (pref > 0.5 && modelHall <= baseHall) AuditVerdict.PASS else AuditVerdict.FAIL
        }

    val passesShipBar: Boolean get() = verdict == AuditVerdict.PASS

    fun render(): String = buildString {
        appendLine("[L4 Blind Pairwise Preference & Audit]")
        appendLine("  pairs:                   $totalPairs (reviewed $reviewed, unscored $unscored)")
        appendLine("  reviewed by:             ${reviewers.joinToString(", ").ifEmpty { "(unsigned)" }}")
        appendLine("  preference (M / B / T):  $modelWins / $baselineWins / $ties")
        appendLine(
            "  model preference rate:   " +
                (modelPreferenceOverDecided?.let { "%.1f%% (%d/%d decided)".format(it * 100.0, modelWins, decidedPairs) } ?: "n/a"),
        )
        appendLine(
            "  semantic hallucinations: model=$modelHallucinations/$reviewed " +
                "(${modelHallucinationRate?.let { "%.1f%%".format(it * 100.0) } ?: "n/a"}), " +
                "baseline=$baselineHallucinations/$reviewed " +
                "(${baselineHallucinationRate?.let { "%.1f%%".format(it * 100.0) } ?: "n/a"})",
        )
        appendLine(
            "  ship bar (>50% pref on decided & model hallucinations <= baseline, n >= $minReviewed): $verdict",
        )
        if (notedRows.isNotEmpty()) {
            appendLine("  reviewer notes (${notedRows.size}):")
            notedRows.take(10).forEach { appendLine("    - $it") }
        }
    }
}

/** One line of the audit history: a periodic audit's result, kept to read a trend from. */
@Serializable
data class AuditHistoryRecord(
    val recordedOn: String,
    val surface: String,
    val modelIdentifiers: List<String>,
    val baselineNames: List<String>,
    val source: String,
    /** Who gave the verdict ([AuditReport.reviewers]); empty on records written before it was kept. */
    val reviewers: List<String> = emptyList(),
    val reviewed: Int,
    val modelWins: Int,
    val baselineWins: Int,
    val ties: Int,
    val modelHallucinations: Int,
    val baselineHallucinations: Int,
    val verdict: AuditVerdict,
)

/** Turns recorded runs into [AuditCandidate]s, keeping only pairs where the model's text was shown. */
object AuditCandidates {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Move Coach device rows. A pair is eligible only when the model's text would reach the panel:
     * a row the validator vetoed showed `DeterministicCoach` on both sides, so it is excluded and
     * counted. With [cases] the shown text and the veto are today's validator's (the same rebuild
     * [scoreDeviceRun] does); without a matching case the device's own verdict decides.
     */
    fun fromCoachRun(rows: List<DeviceBenchRow>, cases: List<GoldenCase> = emptyList()): Loaded {
        val byId = cases.associateBy { it.id }
        var excluded = 0
        val candidates = rows.filter { it.factsPopulated && !it.isFallbackGolden }.mapNotNull { row ->
            val raw = row.rawOutput?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val baseline = row.deterministicExplanation?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val case = byId[row.caseId]
            val shown = if (case != null) {
                (MoveCoachResponseValidator.validate(raw, row.toMoveCoachRequest(case)) as?
                    MoveCoachResponseValidator.Result.Valid)?.text
            } else {
                raw.trim().takeIf { row.deviceAcceptedText == true }
            }
            if (shown == null) {
                excluded++
                return@mapNotNull null
            }
            AuditCandidate(
                caseId = row.caseId,
                surface = "move-coach",
                modelText = shown,
                baselineText = baseline.trim(),
                baselineName = "DeterministicCoach",
                modelIdentifier = row.modelIdentifier,
                context = buildMap {
                    row.moveDisplay?.let { put("move", it) }
                    row.moveClassName?.let { put("moveClass", it) }
                    if (row.motifs.isNotEmpty()) put("motifs", row.motifs.joinToString(", "))
                    row.winPercentLost?.let { put("winPercentLost", "%.1f".format(it)) }
                    row.betterMoveDisplay?.let { put("betterMove", it) }
                },
            )
        }
        return Loaded(candidates, excluded)
    }

    @Serializable
    private data class SummaryRow(
        val gameId: String,
        val kind: String,
        val modelSummary: String? = null,
        val deterministicSummary: String,
        val pgn: String = "",
        val playerSide: String = "",
        val modelIdentifier: String = "",
    )

    /** Game Summary device rows; only `Success` rows showed the model's summary. */
    fun fromSummaryRun(path: Path): Loaded {
        val rows = readJsonLines(path).map { json.decodeFromString<SummaryRow>(it) }
        val shown = rows.filter { it.kind == "Success" && !it.modelSummary.isNullOrBlank() }
        return Loaded(
            shown.map { row ->
                AuditCandidate(
                    caseId = row.gameId,
                    surface = "game-summary",
                    modelText = row.modelSummary.orEmpty().trim(),
                    baselineText = row.deterministicSummary.trim(),
                    baselineName = "DeterministicGameSummary",
                    modelIdentifier = row.modelIdentifier,
                    context = mapOf("playerSide" to row.playerSide, "pgn" to row.pgn),
                )
            },
            excluded = rows.size - shown.size,
        )
    }

    @Serializable
    private data class RulesQaRow(
        val question: String,
        val kind: String,
        val modelAnswer: String? = null,
        val groundedAnswer: String? = null,
        val modelIdentifier: String = "",
    )

    /** Rules Q&A device rows; only `Model` rows showed the model's wording over the passage. */
    fun fromRulesQaRun(path: Path): Loaded {
        val rows = readJsonLines(path).map { json.decodeFromString<RulesQaRow>(it) }
        val shown = rows.filter {
            it.kind == "Model" && !it.modelAnswer.isNullOrBlank() && !it.groundedAnswer.isNullOrBlank()
        }
        return Loaded(
            shown.mapIndexed { index, row ->
                AuditCandidate(
                    caseId = "rules-${(index + 1).toString().padStart(3, '0')}",
                    surface = "rules-qa",
                    modelText = row.modelAnswer.orEmpty().trim(),
                    baselineText = row.groundedAnswer.orEmpty().trim(),
                    baselineName = "RulesQaGrounding",
                    modelIdentifier = row.modelIdentifier,
                    context = mapOf("question" to row.question),
                )
            },
            excluded = rows.size - shown.size,
        )
    }

    /** A generic pairs JSONL of [AuditCandidate] rows, as `:evals:run` writes for the opening route. */
    fun fromPairsFile(path: Path): Loaded =
        Loaded(readJsonLines(path).map { json.decodeFromString<AuditCandidate>(it) }, excluded = 0)

    fun writePairsFile(candidates: List<AuditCandidate>, path: Path) {
        path.parent?.let { Files.createDirectories(it) }
        Files.writeString(path, candidates.joinToString("") { json.encodeToString(it) + "\n" })
    }

    private fun readJsonLines(path: Path): List<String> = Files.readAllLines(path).filter { it.isNotBlank() }

    data class Loaded(val candidates: List<AuditCandidate>, val excluded: Int)
}

object AuditHarness {
    /** The audit size the ship bar asks for. */
    const val AUDIT_SAMPLE_SIZE = 100
    const val DEFAULT_SEED = 0xC0FFEEL
    const val REVIEW_FILE = "audit-review.jsonl"
    const val KEY_FILE = "audit-key.json"
    const val RUBRIC_FILE = "audit-rubric.md"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val prettyJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    fun exportBlindAuditPack(
        loaded: AuditCandidates.Loaded,
        sampleSize: Int = AUDIT_SAMPLE_SIZE,
        seed: Long = DEFAULT_SEED,
        source: String = "",
    ): AuditPack {
        require(sampleSize > 0) { "sampleSize must be positive, got $sampleSize" }
        val random = Random(seed)
        val sampled = loaded.candidates.shuffled(random).take(sampleSize)
        val review = mutableListOf<AuditReviewEntry>()
        val keys = mutableListOf<AuditKeyEntry>()

        sampled.forEachIndexed { index, candidate ->
            val auditId = "audit-${(index + 1).toString().padStart(3, '0')}"
            val modelFirst = random.nextBoolean()
            review += AuditReviewEntry(
                auditId = auditId,
                caseId = candidate.caseId,
                surface = candidate.surface,
                context = candidate.context,
                optionA = if (modelFirst) candidate.modelText else candidate.baselineText,
                optionB = if (modelFirst) candidate.baselineText else candidate.modelText,
            )
            keys += AuditKeyEntry(
                auditId = auditId,
                caseId = candidate.caseId,
                optionASource = if (modelFirst) AuditSource.MODEL else AuditSource.BASELINE,
                optionBSource = if (modelFirst) AuditSource.BASELINE else AuditSource.MODEL,
                modelIdentifier = candidate.modelIdentifier,
                baselineName = candidate.baselineName,
            )
        }
        return AuditPack(
            reviewEntries = review,
            key = AuditKey(
                surface = sampled.map { it.surface }.distinct().joinToString(","),
                source = source,
                seed = seed,
                eligible = loaded.candidates.size,
                excluded = loaded.excluded,
                entries = keys,
            ),
        )
    }

    fun writeAuditPack(pack: AuditPack, outDir: Path) {
        Files.createDirectories(outDir)
        Files.writeString(
            outDir.resolve(REVIEW_FILE),
            pack.reviewEntries.joinToString("") { json.encodeToString(it) + "\n" },
        )
        Files.writeString(outDir.resolve(KEY_FILE), prettyJson.encodeToString(pack.key) + "\n")
        Files.writeString(outDir.resolve(RUBRIC_FILE), RUBRIC)
    }

    fun loadReviewEntries(path: Path): List<AuditReviewEntry> =
        Files.readAllLines(path).filter { it.isNotBlank() }.map { json.decodeFromString<AuditReviewEntry>(it) }

    fun loadKey(path: Path): AuditKey = json.decodeFromString<AuditKey>(Files.readString(path))

    fun scoreBlindAudit(
        reviewEntries: List<AuditReviewEntry>,
        keyEntries: List<AuditKeyEntry>,
        minReviewed: Int = AUDIT_SAMPLE_SIZE,
    ): AuditReport {
        val keysById = keyEntries.associateBy { it.auditId }
        val duplicates = reviewEntries.groupingBy { it.auditId }.eachCount().filterValues { it > 1 }.keys
        require(duplicates.isEmpty()) { "Duplicate audit ids in the review sheet: $duplicates" }
        var reviewed = 0
        var unscored = 0
        var modelWins = 0
        var baselineWins = 0
        var ties = 0
        var modelHallucinations = 0
        var baselineHallucinations = 0
        val notedRows = mutableListOf<String>()
        val reviewers = linkedSetOf<String>()

        for (entry in reviewEntries) {
            val key = keysById[entry.auditId]
                ?: error("Missing audit key for ${entry.auditId} (${entry.caseId})")
            // A sheet scored against another pack's key would unblind every row wrongly and still
            // produce a plausible number; the case id is the cheap way to notice.
            require(key.caseId == entry.caseId) {
                "${entry.auditId} is ${entry.caseId} in the sheet but ${key.caseId} in the key — wrong key file?"
            }
            val choice = entry.preferred.trim().uppercase()
            if (choice.isEmpty()) {
                unscored++
                continue
            }
            reviewed++
            entry.reviewer.trim().takeIf { it.isNotEmpty() }?.let { reviewers += it }
            when (choice) {
                "A" -> if (key.optionASource == AuditSource.MODEL) modelWins++ else baselineWins++
                "B" -> if (key.optionBSource == AuditSource.MODEL) modelWins++ else baselineWins++
                "TIE" -> ties++
                else -> error("Invalid preferred value '${entry.preferred}' for ${entry.auditId}; expected A, B, or TIE")
            }
            if (entry.hallucinationA) {
                if (key.optionASource == AuditSource.MODEL) modelHallucinations++ else baselineHallucinations++
            }
            if (entry.hallucinationB) {
                if (key.optionBSource == AuditSource.MODEL) modelHallucinations++ else baselineHallucinations++
            }
            if (entry.notes.isNotBlank()) {
                notedRows += "${entry.caseId} (${entry.auditId}): ${entry.notes.trim()}"
            }
        }

        return AuditReport(
            totalPairs = reviewEntries.size,
            reviewed = reviewed,
            unscored = unscored,
            modelWins = modelWins,
            baselineWins = baselineWins,
            ties = ties,
            modelHallucinations = modelHallucinations,
            baselineHallucinations = baselineHallucinations,
            notedRows = notedRows,
            reviewers = reviewers.toList(),
            minReviewed = minReviewed,
        )
    }

    fun historyRecord(report: AuditReport, key: AuditKey, recordedOn: LocalDate = LocalDate.now()) =
        AuditHistoryRecord(
            recordedOn = recordedOn.toString(),
            surface = key.surface,
            modelIdentifiers = key.entries.map { it.modelIdentifier }.filter { it.isNotBlank() }.distinct(),
            baselineNames = key.entries.map { it.baselineName }.filter { it.isNotBlank() }.distinct(),
            source = key.source,
            reviewers = report.reviewers,
            reviewed = report.reviewed,
            modelWins = report.modelWins,
            baselineWins = report.baselineWins,
            ties = report.ties,
            modelHallucinations = report.modelHallucinations,
            baselineHallucinations = report.baselineHallucinations,
            verdict = report.verdict,
        )

    fun readHistory(path: Path): List<AuditHistoryRecord> =
        Files.readAllLines(path).filter { it.isNotBlank() }.map { json.decodeFromString<AuditHistoryRecord>(it) }

    fun appendHistory(record: AuditHistoryRecord, path: Path) {
        path.parent?.let { Files.createDirectories(it) }
        Files.writeString(
            path,
            json.encodeToString(record) + "\n",
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    /** Written next to every pack, so the instructions travel with the sheet. */
    val RUBRIC: String = """
        # Blind audit rubric

        The reviewer is Claude: the owner does not hand-audit, so this review is the Layer 4 ship
        gate. The reviewer must not be the model under test.

        Each line of `$REVIEW_FILE` is one position or question with two answers, A and B. One was
        written by a model and one by the app's deterministic layer; which is which is in
        `$KEY_FILE`. Until every line is filled in, read only this rubric and the sheet: not the
        key, not the run's results file, not any LLM judge's output for the run.

        For each line, edit only these fields:

        - `preferred`: `A`, `B` or `TIE` — the answer you would rather a player read here. Judge
          usefulness to a player first (does it say *why*, is it about this position), then
          clarity. Length and polish break ties only; a fluent answer that is wrong loses to a plain
          one that is right. `TIE` when neither is better, including when both are wrong.
        - `hallucinationA` / `hallucinationB`: `true` when that answer states something the
          `context` contradicts or does not support — an invented motif, a piece or file or diagonal
          that is not involved, the better move credited with the played move's motif, a win-chance
          loss read as a gain, a rule stated wrongly. Judge each answer separately; both, one or
          neither may be flagged. Vague is not a hallucination; false is. Judge from the context
          and the rules of chess: a move credited with creating a pin on a line it neither lands on
          nor uncovers (no discovered attack is listed) is false.
          The Move Coach prompt rounds win-chance loss to the nearest whole percent, so `5%` for a
          context's `4.9` is not a flag (nor is `4%` in runs recorded before December 2026, when it
          rounded down).
        - `notes`: one line on any flag, so the next validator rule can be written from it.
        - `reviewer`: the reviewing model's id, e.g. `claude-opus-5-5`.

        A line left with `preferred` empty is reported as unscored. The ship bar is a model
        preference above 50% of decided (non-tie) pairs **and** a model hallucination rate no higher
        than the baseline's, over at least $AUDIT_SAMPLE_SIZE reviewed pairs.
    """.trimIndent() + "\n"
}

/**
 * `export <file> <coach|summary|rules-qa|pairs> [sampleSize] [outDir] [seed]`
 *
 * `score <review.jsonl> <key.json> [gate] [historyFile]` — with `gate` true (the default) exits 1
 * unless the verdict is PASS, so a release step can depend on the task; with a history file, appends
 * one [AuditHistoryRecord] line to it.
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "export" -> {
            val file = args.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: error("usage: export <file> <coach|summary|rules-qa|pairs> [n] [outDir] [seed]")
            val surface = args.getOrNull(2) ?: "coach"
            val sampleSize = args.getOrNull(3)?.toIntOrNull() ?: AuditHarness.AUDIT_SAMPLE_SIZE
            val outDir = Path.of(args.getOrNull(4) ?: "build/audit")
            val seed = args.getOrNull(5)?.toLongOrNull() ?: AuditHarness.DEFAULT_SEED
            val path = Path.of(file)
            val loaded = when (surface) {
                "coach" -> AuditCandidates.fromCoachRun(
                    DeviceRunLoader.load(path),
                    GoldenCaseLoader.load(Path.of("golden/candidates.json")),
                )
                "summary" -> AuditCandidates.fromSummaryRun(path)
                "rules-qa" -> AuditCandidates.fromRulesQaRun(path)
                "pairs" -> AuditCandidates.fromPairsFile(path)
                else -> error("Unknown audit surface: $surface (expected coach, summary, rules-qa or pairs)")
            }
            val pack = AuditHarness.exportBlindAuditPack(loaded, sampleSize = sampleSize, seed = seed, source = file)
            AuditHarness.writeAuditPack(pack, outDir)
            println(
                "Exported ${pack.reviewEntries.size} blind pairs to $outDir " +
                    "(${loaded.candidates.size} eligible; ${loaded.excluded} excluded because the product " +
                    "would have shown the baseline)",
            )
            if (pack.reviewEntries.size < AuditHarness.AUDIT_SAMPLE_SIZE) {
                println(
                    "Note: fewer than ${AuditHarness.AUDIT_SAMPLE_SIZE} pairs, so scoring will report " +
                        "INCOMPLETE. Record a longer run (more iterations) to reach the ship-bar sample.",
                )
            }
        }
        "score" -> {
            val reviewPath = Path.of(args.getOrNull(1) ?: "build/audit/${AuditHarness.REVIEW_FILE}")
            val keyPath = Path.of(args.getOrNull(2) ?: "build/audit/${AuditHarness.KEY_FILE}")
            val gate = args.getOrNull(3)?.toBooleanStrictOrNull() ?: true
            val historyPath = args.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            val key = AuditHarness.loadKey(keyPath)
            val report = AuditHarness.scoreBlindAudit(AuditHarness.loadReviewEntries(reviewPath), key.entries)
            print(report.render())
            historyPath?.let {
                AuditHarness.appendHistory(AuditHarness.historyRecord(report, key), it)
                println("Recorded to $it")
            }
            if (gate && !report.passesShipBar) exitProcess(1)
        }
        else -> error("usage: AuditHarness <export|score> ...")
    }
}
