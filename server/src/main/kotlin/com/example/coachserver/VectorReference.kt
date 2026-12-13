package com.example.coachserver

import com.example.coachapi.Passage

/** Historical Postgres/vector reference; production routes use PassageRetriever. */
interface PassageRepository {
    /**
     * Retrieves up to [limit] passages for a position.
     *
     * [movesSan] is the load-bearing argument, not [embedding]. An opening is a property of its
     * move prefix, so implementations must resolve the line by *exact longest-prefix match* over
     * the corpus move index first, and use the embedding only to fill the remaining slots. A
     * 384-dimension MiniLM vector cannot tell C00 from E00 — measured against the live corpus,
     * embedding-only retrieval answered a French Defence position with four Catalan passages and a
     * Sicilian position with the English Opening.
     *
     * [eco] is a caller-supplied hint used only when the move prefix matches nothing.
     */
    fun retrieve(
        embedding: FloatArray,
        limit: Int = 4,
        movesSan: List<String> = emptyList(),
        eco: String? = null,
    ): RetrievalResult

    fun upsert(passage: Passage, embedding: FloatArray, eco: String? = null, moves: String? = null)
}

internal const val EMBEDDING_DIMENSIONS = 384
