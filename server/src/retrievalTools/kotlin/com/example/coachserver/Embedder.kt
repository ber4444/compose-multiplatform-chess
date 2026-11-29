package com.example.coachserver

fun interface Embedder {
    fun embed(text: String): FloatArray
}

internal const val VECTOR_DIMENSIONS = 384
internal const val VECTOR_BOOK_LIMIT = 2
