package com.example.evals

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

/**
 * Layer 4 blind pairwise preference + semantic-hallucination audit harness.
 *
 * Automated validators catch syntactic/fact-table violations, not subtle semantic contradictions
 * or coaching usefulness. This tool builds a blinded `n=100` A/B review sheet pairing model
 * output against `deterministicExplanation` (with no model labels in the review file) and scores
 * completed audits against an explicit ship bar: >50% preference on decided pairs and no higher
 * semantic hallucination rate than the deterministic baseline.
 */
@Serializable
data class AuditReviewEntry(
    val auditId: String,
    val caseId: String,
    val moveDisplay: String? = null,
    val moveClassName: String? = null,
    val motifs: List<String> = emptyList(),
    val winPercentLost: Double? = null,
    val betterMoveDisplay: String? = null,
    val optionA: String,
    val optionB: String,
    val preferred: String = "",
    val hallucinationA: Boolean = false,
    val hallucinationB: Boolean = false,
    val notes: String = "",
)

enum class AuditSource { MODEL, DETERMINISTIC }

@Serializable
data class AuditKeyEntry(
    val auditId: String,
    val caseId: String,
    val optionASource: AuditSource,
    val optionBSource: AuditSource,
    val modelIdentifier: String = "",
)

data class AuditPack(
    val reviewEntries: List<AuditReviewEntry>,
    val keyEntries: List<AuditKeyEntry>,
)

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
) {
    val decidedPairs: Int get() = modelWins + baselineWins
    val modelPreferenceOverDecided: Double?
        get() = if (decidedPairs == 0) null else modelWins.toDouble() / decidedPairs
    val modelHallucinationRate: Double?
        get() = if (reviewed == 0) null else modelHallucinations.toDouble() / reviewed
    val baselineHallucinationRate: Double?
        get() = if (reviewed == 0) null else baselineHallucinations.toDouble() / reviewed
    val passesShipBar: Boolean
        get() {
            val pref = modelPreferenceOverDecided ?: return false
            val modelHall = modelHallucinationRate ?: return false
            val baseHall = baselineHallucinationRate ?: return false
            return pref > 0.5 && modelHall <= baseHall
        }

    fun render(): String = buildString {
        appendLine("[L4 Blind Pairwise Preference & Hand-Audit]")
        appendLine("  pairs:                  $totalPairs (reviewed $reviewed, unscored $unscored)")
        appendLine("  preference (M / D / T): $modelWins / $baselineWins / $ties")
        appendLine(
            "  model preference rate:  " +
                (modelPreferenceOverDecided?.let { "%.1f%% (%d/%d decided)".format(it * 100.0, modelWins, decidedPairs) } ?: "n/a"),
        )
        appendLine(
            "  semantic hallucinations:model=$modelHallucinations/$reviewed " +
                "(${modelHallucinationRate?.let { "%.1f%%".format(it * 100.0) } ?: "n/a"}), " +
                "deterministic=$baselineHallucinations/$reviewed " +
                "(${baselineHallucinationRate?.let { "%.1f%%".format(it * 100.0) } ?: "n/a"})",
        )
        appendLine("  ship bar (>50% pref & <= baseline hallucinations): ${if (passesShipBar) "PASS" else "FAIL"}")
        if (notedRows.isNotEmpty()) {
            appendLine("  reviewer notes (${notedRows.size}):")
            notedRows.take(10).forEach { appendLine("    - $it") }
        }
    }
}

object AuditHarness {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val prettyJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    fun exportBlindAuditPack(
        rows: List<DeviceBenchRow>,
        sampleSize: Int = 100,
        seed: Long = 0xC0FFEEL,
    ): AuditPack {
        require(sampleSize > 0) { "sampleSize must be positive, got $sampleSize" }
        val eligible = rows.filter {
            it.factsPopulated &&
                !it.isFallbackGolden &&
                !it.rawOutput.isNullOrBlank() &&
                !it.deterministicExplanation.isNullOrBlank()
        }
        val random = Random(seed)
        val sampled = eligible.shuffled(random).take(sampleSize)
        val review = mutableListOf<AuditReviewEntry>()
        val keys = mutableListOf<AuditKeyEntry>()

        sampled.forEachIndexed { index, row ->
            val auditId = "audit-${(index + 1).toString().padStart(3, '0')}"
            val modelText = row.rawOutput!!.trim()
            val baselineText = row.deterministicExplanation!!.trim()
            val modelFirst = random.nextBoolean()
            val optionA = if (modelFirst) modelText else baselineText
            val optionB = if (modelFirst) baselineText else modelText
            val aSource = if (modelFirst) AuditSource.MODEL else AuditSource.DETERMINISTIC
            val bSource = if (modelFirst) AuditSource.DETERMINISTIC else AuditSource.MODEL

            review += AuditReviewEntry(
                auditId = auditId,
                caseId = row.caseId,
                moveDisplay = row.moveDisplay,
                moveClassName = row.moveClassName,
                motifs = row.motifs,
                winPercentLost = row.winPercentLost,
                betterMoveDisplay = row.betterMoveDisplay,
                optionA = optionA,
                optionB = optionB,
            )
            keys += AuditKeyEntry(
                auditId = auditId,
                caseId = row.caseId,
                optionASource = aSource,
                optionBSource = bSource,
                modelIdentifier = row.modelIdentifier,
            )
        }
        return AuditPack(reviewEntries = review, keyEntries = keys)
    }

    fun writeAuditPack(pack: AuditPack, outDir: Path) {
        Files.createDirectories(outDir)
        val reviewPath = outDir.resolve("audit-review.jsonl")
        val keyPath = outDir.resolve("audit-key.json")
        Files.writeString(
            reviewPath,
            pack.reviewEntries.joinToString("\n") { json.encodeToString(it) } +
                if (pack.reviewEntries.isEmpty()) "" else "\n",
        )
        Files.writeString(keyPath, prettyJson.encodeToString(pack.keyEntries) + "\n")
    }

    fun loadReviewEntries(path: Path): List<AuditReviewEntry> =
        Files.readAllLines(path).filter { it.isNotBlank() }.map { json.decodeFromString(it) }

    fun loadKeyEntries(path: Path): List<AuditKeyEntry> =
        json.decodeFromString(Files.readString(path))

    fun scoreBlindAudit(
        reviewEntries: List<AuditReviewEntry>,
        keyEntries: List<AuditKeyEntry>,
    ): AuditReport {
        val keysById = keyEntries.associateBy { it.auditId }
        var reviewed = 0
        var unscored = 0
        var modelWins = 0
        var baselineWins = 0
        var ties = 0
        var modelHallucinations = 0
        var baselineHallucinations = 0
        val notedRows = mutableListOf<String>()

        for (entry in reviewEntries) {
            val key = keysById[entry.auditId]
                ?: error("Missing audit key for ${entry.auditId} (${entry.caseId})")
            val choice = entry.preferred.trim().uppercase()
            if (choice.isEmpty()) {
                unscored++
                continue
            }
            reviewed++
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
        )
    }
}

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "export" -> {
            val file = args.getOrNull(1) ?: error("usage: export <results.jsonl> [sampleSize] [outDir]")
            val sampleSize = args.getOrNull(2)?.toIntOrNull() ?: 100
            val outDir = Path.of(args.getOrNull(3) ?: "build/audit")
            val rows = DeviceRunLoader.load(Path.of(file))
            val pack = AuditHarness.exportBlindAuditPack(rows, sampleSize = sampleSize)
            AuditHarness.writeAuditPack(pack, outDir)
            println("Exported ${pack.reviewEntries.size} blind audit pairs to $outDir")
        }
        "score" -> {
            val reviewPath = Path.of(args.getOrNull(1) ?: "build/audit/audit-review.jsonl")
            val keyPath = Path.of(args.getOrNull(2) ?: "build/audit/audit-key.json")
            val report = AuditHarness.scoreBlindAudit(
                AuditHarness.loadReviewEntries(reviewPath),
                AuditHarness.loadKeyEntries(keyPath),
            )
            print(report.render())
        }
        else -> error("usage: AuditHarness <export|score> ...")
    }
}
