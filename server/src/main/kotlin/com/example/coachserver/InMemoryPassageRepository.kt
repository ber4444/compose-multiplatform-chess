package com.example.coachserver

import com.example.coachapi.CorpusDiagnostics
import com.example.coachapi.Passage

/**
 * Exact opening identification followed by BM25 over the immutable corpus baked into the image.
 * Book passages always lead: composers quote the first passage's first sentence.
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
        val ranked = rows.filter { (scores[it.passage.sourceId] ?: 0.0) > 0.0 }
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
        // Reserve one available slot for a relevant concept. Otherwise the many same-ECO lines
        // consume all four slots and a chat question about development never sees that reference.
        add(ranked.filter { it.eco == null }.take(1))
        if (resolvedEco != null) add(ranked.filter { it.eco == resolvedEco })
        add(ranked)
        return RetrievalResult(collected.values.toList(), resolvedEco)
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
