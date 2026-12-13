package com.example.coachserver

import java.nio.file.Path
import kotlin.io.path.fileSize

/** Packages the checked-in corpus without a model download or embedding passes. */
object BuildCorpusIndexMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val environment = System.getenv()
        val directory = Path.of(environment["COACH_CORPUS_DIR"] ?: "corpus")
        val output = Path.of(environment["COACH_CORPUS_INDEX"] ?: DEFAULT_INDEX_PATH)
        val entries = SeedMain.loadCorpus(directory)
        val manifest = CorpusSeedManifest.from(entries)
        val rows = entries.map { IndexedPassage(it.passage, it.eco?.uppercase(), it.moves) }
        CorpusIndexFile.write(output, CorpusIndex(manifest, rows))
        println("Corpus index written: path=$output bytes=${output.fileSize()} rows=${rows.size} version=${manifest.version}")
    }

    const val DEFAULT_INDEX_PATH = "corpus-index.bin"
}
