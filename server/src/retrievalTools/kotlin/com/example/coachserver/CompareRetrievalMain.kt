package com.example.coachserver

import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.measureNanoTime

/** Reproducible, explicitly bounded comparison; never included in the deployed server. */
object CompareRetrievalMain {
    private data class Probe(val group: String, val question: String, val expected: String, val moves: List<String> = emptyList())

    @JvmStatic
    fun main(args: Array<String>) {
        val env = System.getenv()
        val entries = SeedMain.loadCorpus(Path.of(env["COACH_CORPUS_DIR"] ?: "server/corpus"))
        val lexical = InMemoryPassageRepository(entries.map { IndexedPassage(it.passage, it.eco, it.moves) })
        val probes = listOf(
            Probe("opening", "", "B20", listOf("e4", "c5")),
            Probe("opening", "", "C00", listOf("e4", "e6")),
            Probe("opening", "", "B10", listOf("e4", "c6")),
            Probe("opening", "", "C60", listOf("e4", "e5", "Nf3", "Nc6", "Bb5")),
            Probe("opening", "", "C50", listOf("e4", "e5", "Nf3", "Nc6", "Bc4")),
            Probe("opening", "", "D06", listOf("d4", "d5", "c4")),
            Probe("opening", "", "E60", listOf("d4", "Nf6", "c4", "g6")),
            Probe("opening", "", "A10", listOf("c4")),
            Probe("concept", "Why should I develop knights and bishops early?", "Development"),
            Probe("concept", "How does castling protect my king?", "King safety"),
            Probe("concept", "Should I capture or maintain pawn tension?", "Pawn tension"),
            Probe("concept", "Why control central squares?", "Central control"),
            // Additional paraphrases are reported separately from the four regression questions.
            Probe("paraphrase", "Why avoid moving the same piece repeatedly?", "Development"),
            Probe("paraphrase", "How do I connect my rooks?", "King safety"),
            Probe("paraphrase", "Why not release the pawn tension yet?", "Pawn tension"),
            Probe("paraphrase", "Can pieces influence the center without occupying it?", "Central control"),
            Probe("paraphrase", "Is it okay to leave my king uncastled?", "King safety"),
            Probe("paraphrase", "How can I restrict the opponent's activity in the middle?", "Central control"),
            Probe("paraphrase", "Should I bring bishops into the game?", "Development"),
            Probe("paraphrase", "Should opposing pawns capture or advance?", "Pawn tension"),
        ).flatMap { probe ->
            if (probe.group == "opening") listOf(probe)
            else listOf(probe, probe.copy(group = "${probe.group}+book", moves = listOf("e4", "c5")))
        }
        val output = StringBuilder("# MiniLM versus BM25 retrieval\n\n")
        output.append("Corpus: ${entries.size} rows; pinned MiniLM revision 5641a7880f40ebf4035d05e60c5f9b7a9c272c84.\n\n")
        output.append("Opening metric: correct top passage and resolved ECO. Concept metric: expected reference among four passages.\n")
        output.append("These are small, hand-labeled probes, not a general semantic-search benchmark. Paraphrases were not used to tune the scorer.\n\n")
        output.append("This compares complete pipelines: BM25 also reserves one concept slot after book hits. Improvements with a book match include that policy change, not only the scoring algorithm.\n\n")
        OnnxMiniLmEmbedder(Path.of(checkNotNull(env["COACH_EMBEDDING_MODEL"])), Path.of(checkNotNull(env["COACH_EMBEDDING_VOCAB"]))).use { embedder ->
            val rows = entries.mapIndexed { index, entry ->
                if ((index + 1) % 500 == 0) println("Baseline embedded ${index + 1}/${entries.size}")
                VectorIndexedPassage(entry.passage, embedder.embed("${entry.passage.title}. ${entry.passage.text}"), entry.eco, entry.moves)
            }
            val vector = VectorPassageRepository(rows)
            data class Result(val probe: Probe, val vectorHit: Boolean, val lexicalHit: Boolean, val vectorIds: String, val lexicalIds: String)
            var vectorNs = 0L
            var lexicalNs = 0L
            val results = probes.map { probe ->
                val moves = probe.moves.take(12).joinToString(" ")
                val oldQuery = "opening after ${moves.ifBlank { "the supplied position" }} ${probe.question}".trim()
                val newQuery = "$moves ${probe.question}".trim()
                lateinit var before: RetrievalResult
                lateinit var after: RetrievalResult
                vectorNs += measureNanoTime { before = vector.retrieve(embedder.embed(oldQuery), 4, probe.moves, null) }
                lexicalNs += measureNanoTime { after = lexical.retrieve(newQuery, 4, probe.moves, null) }
                fun hit(result: RetrievalResult) = if (probe.group == "opening") {
                    result.resolvedEco == probe.expected && result.passages.firstOrNull()?.title?.startsWith(probe.expected) == true
                } else result.passages.any { it.title.removePrefix("# ") == probe.expected }
                Result(probe, hit(before), hit(after), before.passages.joinToString { it.sourceId }, after.passages.joinToString { it.sourceId })
            }
            output.append("| Group | MiniLM | BM25 |\n|---|---:|---:|\n")
            results.groupBy { it.probe.group }.forEach { (group, rows) ->
                output.append("| $group | ${rows.count { it.vectorHit }}/${rows.size} | ${rows.count { it.lexicalHit }}/${rows.size} |\n")
            }
            output.append("\nMean request retrieval time (single local run, including query embedding, excluding corpus construction): ")
            output.append("MiniLM %.2f ms; BM25 %.2f ms. Not a production latency or memory measurement.\n\n".format(vectorNs / 1e6 / results.size, lexicalNs / 1e6 / results.size))
            output.append("| Group | Question / moves | Expected | MiniLM hit | BM25 hit |\n|---|---|---|---|---|\n")
            results.forEach { row ->
                output.append("| ${row.probe.group} | ${row.probe.question.ifBlank { row.probe.moves.joinToString(" ") }} | ${row.probe.expected} | ${row.vectorHit} | ${row.lexicalHit} |\n")
            }
            output.append("\n## Retrieved source ids\n\n")
            results.forEach { row ->
                output.append("- ${row.probe.group}: ${row.probe.question.ifBlank { row.probe.moves.joinToString(" ") }}\n  - MiniLM: ${row.vectorIds}\n  - BM25: ${row.lexicalIds}\n")
            }
        }
        val path = Path.of(env["COACH_RETRIEVAL_REPORT"] ?: "server/build/retrieval-comparison.md")
        path.parent?.let(Files::createDirectories)
        Files.writeString(path, output)
        println(output.toString().substringBefore("## Retrieved source ids"))
        println("Full comparison written to $path")
    }
}
