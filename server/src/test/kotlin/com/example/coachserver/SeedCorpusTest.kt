package com.example.coachserver

import com.example.coachapi.OpeningExplainRequest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SeedCorpusTest {
    @Test
    fun `seed manifest changes when a corpus record changes`() {
        val original = listOf(
            SeedMain.CorpusEntry(com.example.coachapi.Passage("a", "A", "First insight."), eco = "A00", moves = "a3"),
            SeedMain.CorpusEntry(com.example.coachapi.Passage("b", "B", "Second insight."), eco = "B00", moves = "e4"),
        )
        val changed = original.dropLast(1) +
            SeedMain.CorpusEntry(com.example.coachapi.Passage("b", "B", "Changed insight."), eco = "B00", moves = "e4")

        val manifest = CorpusSeedManifest.from(original)

        assertEquals(2, manifest.expectedRowCount)
        assertEquals("b", manifest.finalSourceId)
        assertEquals(64, manifest.version.length)
        assertNotEquals(manifest.version, CorpusSeedManifest.from(changed).version)
    }

    @Test
    fun `checked in corpus contains all five ECO volumes and concept notes`() {
        val entries = SeedMain.loadCorpus(Path.of("corpus"))

        assertTrue(entries.size > 3_800, "Expected the complete Lichess corpus plus concept notes")
        ('a'..'e').forEach { volume ->
            assertTrue(
                entries.any { it.passage.sourceId.startsWith("lichess-$volume-") },
                "Missing ECO volume $volume",
            )
        }
        assertTrue(entries.any { it.passage.sourceId.startsWith("concept-") })
    }

    @Test
    fun `no corpus passage title keeps a markdown heading marker`() {
        // Titles are quoted verbatim ("Central control: Controlling central squares…"), so a stray
        // '#' left by the markdown loader reaches the user. It did: a deployed template-v1 answer on
        // 2026-11-28 read "… # Central control: Controlling central squares …".
        val entries = SeedMain.loadCorpus(Path.of("corpus"))

        val marked = entries.filter { it.passage.title.startsWith("#") }.map { it.passage.title }
        assertTrue(marked.isEmpty(), "Titles still carrying '#': $marked")
        assertTrue(entries.none { it.passage.title.isBlank() }, "Every passage needs a title")

        val headings = Files.readAllLines(Path.of("corpus/concepts.md"))
            .filter { it.startsWith("## ") }
            .map { it.removePrefix("## ").trim() }
        val conceptTitles = entries.filter { it.passage.sourceId.startsWith("concept-") }.map { it.passage.title }
        assertEquals(headings, conceptTitles)
    }

    @Test
    fun `template answer quoting a concept passage carries no heading marker`() {
        val concept = SeedMain.loadCorpus(Path.of("corpus"))
            .first { it.passage.sourceId.startsWith("concept-") }.passage

        val text = TemplateComposer().compose(
            OpeningExplainRequest(fen = "startpos", movesSan = listOf("e4")),
            listOf(concept),
        ).text

        assertTrue(text.startsWith("${concept.title}: "), text)
        assertFalse('#' in text, text)
    }
}
