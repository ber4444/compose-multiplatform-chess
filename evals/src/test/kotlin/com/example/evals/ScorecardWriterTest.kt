package com.example.evals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * The scorecard table is assembled by hand from three renderers: available rows, unavailable rows,
 * and `ScorecardWriter.MANUAL_ROWS`. Nothing ties their cell counts to the header, so a column
 * added to one renderer silently shifts every value in the others. Markdown still renders the
 * table, just with each figure under the wrong heading. The manual device rows published their
 * fluency figures under `Diag terminal` for exactly that reason.
 */
class ScorecardWriterTest {

    private val stats = listOf(
        // A row that collected diagnostics, so the Diag cells carry percentages.
        RouteStats(
            route = "with-diagnostics",
            collection = CollectionMode.AUTOMATED,
            cases = 10,
            groundingViolations = 1,
            diagnosticsCollected = 10,
            diagTerminalViolations = 2,
        ),
        // A row with a note: the note is appended inside the Collection cell.
        RouteStats(route = "with-note", collection = CollectionMode.OPTIONAL, note = "a note", cases = 5),
        // A row that never ran renders its own line of dashes.
        RouteStats(route = "not-run", collection = CollectionMode.OPTIONAL, available = false, note = "KEY not set"),
    )

    private val rendered = ScorecardWriter.render(totalCases = 10, openingCases = 10, stats = stats)

    private val table: List<List<String>> = rendered.lines()
        .dropWhile { !it.startsWith("| Route |") }
        .takeWhile { it.startsWith("|") }
        .map(::cells)

    private val header get() = table.first()
    private val body get() = table.drop(2) // header + `|---|` separator

    @Test
    fun everyTableRowHasTheHeadersCellCount() {
        assertTrue(table.size > 2, "no scorecard table found in:\n$rendered")
        val wrong = table.filter { it.size != header.size }
        assertTrue(
            wrong.isEmpty(),
            "header has ${header.size} cells; these rows do not:\n" +
                wrong.joinToString("\n") { "${it.size} cells: ${it.first()}" },
        )
    }

    @Test
    fun theCheckCoversEveryRowKind() {
        // A count check that never sees a manual row would pass over the exact bug it exists for.
        val routes = body.map { it.first() }
        assertTrue("with-diagnostics" in routes)
        assertTrue("not-run" in routes)
        assertTrue("mlkit-aicore-full" in routes, "manual rows missing from the table: $routes")
    }

    @Test
    fun manualRowValuesLandUnderTheirOwnColumns() {
        // Equal cell counts do not prove alignment (two swapped cells still count right), so pin one
        // manual row's values by column name.
        val mlkit = row("mlkit-aicore-full")
        assertEquals("L4", mlkit.cell("Layer"))
        assertEquals("100", mlkit.cell("Cases"))
        assertEquals("9.0%", mlkit.cell("Grounding violation"))
        assertEquals("—", mlkit.cell("Diag retrieval"))
        assertEquals("—", mlkit.cell("Diag terminal"))
        assertEquals("—", mlkit.cell("Diag corpus"))
        assertEquals("79.0%", mlkit.cell("Fluency violation"))
        assertEquals("1.0%", mlkit.cell("Length violation"))
        assertTrue(mlkit.cell("Collection").startsWith("manual ("))
    }

    @Test
    fun automatedRowDiagnosticsLandUnderTheirOwnColumns() {
        val diag = row("with-diagnostics")
        assertEquals("L2", diag.cell("Layer"))
        assertEquals("10.0%", diag.cell("Grounding violation"))
        assertEquals("0.0%", diag.cell("Diag retrieval"))
        assertEquals("20.0%", diag.cell("Diag terminal"))
        assertEquals("automated", diag.cell("Collection"))
    }

    @Test
    fun scorecardIncludesAllFourEvaluationLayersInOverviewTable() {
        assertTrue("## Evaluation layers" in rendered)
        EvalLayer.entries.forEach { layer ->
            assertTrue("**${layer.code}: ${layer.title}**" in rendered, "missing ${layer.code} from overview")
        }
    }

    @Test
    fun blindReviewsListFailuresToo() {
        val history = AuditHarness.readHistory(Path.of("audits/history.jsonl"))
        val section = ScorecardWriter.render(10, 10, stats, history)
            .substringAfter("## Blind reviews").substringBefore("## Route scorecard")

        val rows = section.lines().filter { it.startsWith("| 20") }
        assertEquals(history.size, rows.size)
        assertTrue(rows.any { it.endsWith("| FAIL |") } && rows.any { it.endsWith("| PASS |") })
        assertTrue("## Blind reviews" !in rendered, "no history, no section")
    }

    private fun row(route: String): List<String> =
        body.firstOrNull { it.first() == route } ?: error("no row for $route in:\n$rendered")

    private fun List<String>.cell(column: String): String {
        val index = header.indexOf(column)
        check(index >= 0) { "no column named '$column' in $header" }
        return this[index]
    }

    private fun cells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split("|").map(String::trim)
}
