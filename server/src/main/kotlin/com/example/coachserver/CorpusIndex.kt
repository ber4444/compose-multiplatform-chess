package com.example.coachserver

import com.example.coachapi.Passage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path

/** Maximum exact book hits before adding question-relevant references. */
internal const val BOOK_LIMIT = 2

/** Text and exact opening keys; embeddings are no longer part of the deployment artifact. */
data class IndexedPassage(val passage: Passage, val eco: String?, val moves: String?)

data class CorpusIndex(val manifest: CorpusSeedManifest, val rows: List<IndexedPassage>)

/** Version 2 stores only text and structured keys. Version 1 contained MiniLM vectors. */
object CorpusIndexFile {

    private const val MAGIC = "CHESSIDX"
    private const val FORMAT_VERSION = 2

    fun write(path: Path, index: CorpusIndex) {
        path.parent?.let(Files::createDirectories)
        DataOutputStream(BufferedOutputStream(Files.newOutputStream(path))).use { out ->
            out.writeBytes(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.writeString(index.manifest.version)
            out.writeInt(index.manifest.expectedRowCount)
            out.writeString(index.manifest.finalSourceId)
            out.writeInt(index.rows.size)
            index.rows.forEach { row ->
                out.writeString(row.passage.sourceId)
                out.writeString(row.passage.title)
                out.writeString(row.passage.text)
                out.writeString(row.eco.orEmpty())
                out.writeString(row.moves.orEmpty())
            }
        }
    }

    fun read(path: Path): CorpusIndex {
        require(Files.exists(path)) {
            "Corpus index $path is missing. It is generated at image build time by " +
                "BuildCorpusIndexMain (see server/Dockerfile); build it locally with " +
                "`./gradlew :server:buildCorpusIndex`."
        }
        DataInputStream(BufferedInputStream(Files.newInputStream(path))).use { input ->
            val magic = ByteArray(MAGIC.length).also(input::readFully).decodeToString()
            check(magic == MAGIC) { "$path is not a corpus index (bad magic '$magic')" }
            val formatVersion = input.readInt()
            check(formatVersion == FORMAT_VERSION) {
                "Corpus index $path is format v$formatVersion; this build reads v$FORMAT_VERSION. " +
                    "Rebuild the image so the index is regenerated."
            }
            val manifest = CorpusSeedManifest(
                version = input.readString(),
                expectedRowCount = input.readInt(),
                finalSourceId = input.readString(),
            )
            val rowCount = input.readInt()
            val rows = ArrayList<IndexedPassage>(rowCount)
            repeat(rowCount) {
                val sourceId = input.readString()
                val title = input.readString()
                val text = input.readString()
                val eco = input.readString().takeIf(String::isNotEmpty)
                val moves = input.readString().takeIf(String::isNotEmpty)
                rows += IndexedPassage(Passage(sourceId, title, text), eco, moves)
            }
            check(rows.size == manifest.expectedRowCount) {
                "Corpus index $path holds ${rows.size} rows but its manifest expects ${manifest.expectedRowCount}"
            }
            return CorpusIndex(manifest, rows)
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.encodeToByteArray()
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readString(): String {
        val bytes = ByteArray(readInt())
        readFully(bytes)
        return bytes.decodeToString()
    }
}
