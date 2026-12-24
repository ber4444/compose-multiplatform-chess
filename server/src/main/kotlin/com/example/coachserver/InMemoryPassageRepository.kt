package com.example.coachserver

import com.example.coachapi.CorpusDiagnostics
import com.example.coachapi.Passage

/**
 * Exact opening identification followed by BM25 over the immutable corpus baked into the image.
 * Book passages always lead: composers quote the first passage's first sentence.
 *
 * Once moves are on the board, every book passage returned is a line the game went through: the
 * played moves or a prefix of them. The lexical fill used to rank the resolved ECO's other lines by
 * SAN-token overlap, and A00 alone holds dozens of unrelated irregular openings, so 99 of the 100
 * golden explainer requests carried a line that was never played (a continuation or a sibling).
 * Composers and the provider prompt treat every passage as evidence about this game.
 */
class InMemoryPassageRepository(rows: List<IndexedPassage>) : PassageRetriever {
    private val rows = rows.toList()
    private val book = this.rows.filter { !it.moves.isNullOrEmpty() }.sortedByDescending { it.moves!!.length }
    private val bm25 = Bm25Index(this.rows.map { it.passage })

    constructor(index: CorpusIndex) : this(index.rows)

    override fun retrieve(query: String, limit: Int, movesSan: List<String>, eco: String?): RetrievalResult {
        require(limit >= 0) { "limit must not be negative" }
        val normalized = MoveSequence.normalizeSan(movesSan)
        val matched = book.firstOrNull {
            normalized.isNotEmpty() && (normalized == it.moves || normalized.startsWith("${it.moves} "))
        }?.moves
        val bookHits = if (matched == null) emptyList() else book.filter { it.moves == matched }
            .sortedBy { it.passage.sourceId }.take(minOf(BOOK_LIMIT, limit))
        val resolvedEco = bookHits.firstOrNull()?.eco ?: eco?.uppercase()
        if (limit == 0) return RetrievalResult(emptyList(), resolvedEco)
        val scores = bm25.scores(query)
        val ranked = rows.filter { (scores[it.passage.sourceId] ?: 0.0) > 0.0 && it.isOnBoard(normalized) }
            .sortedWith(compareByDescending<IndexedPassage> { scores.getValue(it.passage.sourceId) }
                .thenBy { it.passage.sourceId })
        val collected = LinkedHashMap<String, Passage>()
        fun add(candidates: List<IndexedPassage>) {
            for (row in candidates) {
                if (collected.size == limit) break
                collected.putIfAbsent(row.passage.sourceId, row.passage)
            }
        }
        add(bookHits)
        // Reserve slots for relevant concepts. Otherwise the many same-ECO lines consume all four
        // slots and a chat question about development never sees that reference. Two, because an
        // opening usually shows more than one theme; the last slot stays free for a played line.
        add(ranked.filter { it.eco == null }.take(CONCEPT_LIMIT))
        if (resolvedEco != null) add(ranked.filter { it.eco == resolvedEco })
        add(ranked)
        return RetrievalResult(collected.values.toList(), resolvedEco)
    }

    /**
     * Concepts always qualify, and with no moves every line is still ahead of the game, so a
     * question at the start position can retrieve any opening. With moves, a book line qualifies
     * only if the game played it, the same prefix rule the exact book tier matches with.
     */
    private fun IndexedPassage.isOnBoard(board: String): Boolean {
        val line = moves
        return line.isNullOrEmpty() || board.isEmpty() || board == line || board.startsWith("$line ")
    }

    private companion object {
        const val CONCEPT_LIMIT = 2
    }
}

/** Corpus health comes from the same manifest as the data, without an external service. */
class IndexCorpusStatusReader(private val index: CorpusIndex) : CorpusStatusReader {
    override fun read(): CorpusDiagnostics = CorpusDiagnostics(
        ready = true,
        seedVersion = index.manifest.version,
        rowCount = index.manifest.expectedRowCount,
        finalSourceId = index.manifest.finalSourceId,
    )
}
