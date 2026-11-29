package com.example.coachserver

import java.nio.file.Path

object LegacySeedMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val environment = System.getenv()
        val dataSource = createDataSource(requireEnvironment(environment, "DATABASE_URL"))
        applySchema(dataSource)
        val embedder = OnnxMiniLmEmbedder(
            Path.of(requireEnvironment(environment, "COACH_EMBEDDING_MODEL")),
            Path.of(requireEnvironment(environment, "COACH_EMBEDDING_VOCAB")),
        )
        val repository = PostgresPassageRepository(dataSource)
        val corpusDirectory = Path.of(environment["COACH_CORPUS_DIR"] ?: "corpus")
        val passages = SeedMain.loadCorpus(corpusDirectory)
        val manifest = CorpusSeedManifest.from(passages)
        embedder.use { embedding ->
            val rows = passages.map { entry ->
                SeededPassage(
                    passage = entry.passage,
                    embedding = embedding.embed("${entry.passage.title}. ${entry.passage.text}"),
                    eco = entry.eco,
                    moves = entry.moves,
                )
            }
            repository.replaceCorpus(rows, manifest) { completed, total ->
                println("Seeded $completed/$total passages")
            }
        }
        dataSource.close()
        println(
            "Seed complete: version=${manifest.version} rows=${manifest.expectedRowCount} " +
                "finalSourceId=${manifest.finalSourceId} corpus=$corpusDirectory",
        )
    }

    private fun requireEnvironment(environment: Map<String, String>, name: String): String =
        requireNotNull(environment[name]?.takeIf(String::isNotBlank)) { "$name must be set" }
}
