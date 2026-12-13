package com.example.coachserver

import com.example.coachapi.Passage
import kotlin.math.ln

/** Immutable, pre-tokenized BM25 statistics over one corpus. No per-request model or I/O. */
internal class Bm25Index(passages: List<Passage>) {
    private val documents = passages.associate { passage ->
        // Titles are concise relevance labels; give them the same weighting as the rules lookup.
        passage.sourceId to tokenize("${passage.title} ${passage.title} ${passage.title} ${passage.text}")
    }
    private val counts = documents.mapValues { (_, words) -> words.groupingBy { it }.eachCount() }
    private val averageLength = documents.values.map { it.size }.average().takeIf { it > 0 } ?: 1.0
    private val inverseFrequency = documents.values.flatMap { it.toSet() }.groupingBy { it }.eachCount()
        .mapValues { (_, frequency) -> ln(1.0 + (documents.size - frequency + 0.5) / (frequency + 0.5)) }

    fun scores(query: String): Map<String, Double> {
        val terms = tokenize(query).distinct()
        if (terms.isEmpty()) return emptyMap()
        return counts.mapValues { (id, frequencies) ->
            terms.sumOf { term ->
                val frequency = frequencies[term]?.toDouble() ?: return@sumOf 0.0
                val length = documents.getValue(id).size
                inverseFrequency.getValue(term) * frequency * (K1 + 1) /
                    (frequency + K1 * (1 - B + B * length / averageLength))
            }
        }
    }

    private fun tokenize(text: String): List<String> = WORD.findAll(text.lowercase())
        .map { it.value }.filter { it !in STOP_WORDS && it.length > 1 }.map(::normalize).toList()

    private fun normalize(term: String): String = when {
        term.startsWith("develop") -> "develop"
        term.startsWith("castl") -> "castle"
        term.startsWith("captur") -> "capture"
        term in setOf("central", "centre", "center") -> "center"
        term in setOf("defense", "defence") -> "defence"
        term.endsWith("ies") && term.length > 4 -> term.dropLast(3) + "y"
        term.endsWith("s") && term.length > 3 -> term.dropLast(1)
        else -> term
    }

    private companion object {
        const val K1 = 1.2
        const val B = 0.75
        val WORD = Regex("[a-z0-9]+")
        val STOP_WORDS = setOf(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "could", "do", "does", "for", "from",
            "how", "i", "in", "is", "it", "my", "of", "on", "or", "should", "the", "then", "to", "what",
            "when", "where", "which", "why", "with", "would", "you", "your", "after", "please",
        )
    }
}
