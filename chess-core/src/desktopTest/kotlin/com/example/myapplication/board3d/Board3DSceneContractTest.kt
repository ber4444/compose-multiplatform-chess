package com.example.myapplication.board3d

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins the wire string that the Three.js renderer package parses. The same fixture is read by
 * `threejs-renderer/test/scene-contract.test.js`, so a change on either side fails a test on the
 * other until both agree. Changing the fixture means bumping `SCENE_CONTRACT_VERSION` in
 * `threejs-renderer/src/scene-contract.js` and publishing a new package version.
 */
class Board3DSceneContractTest {

    @Test
    fun encodeMatchesSharedRendererFixture() {
        val e1 = BoardSquare(row = 7, col = 4)
        val g8 = BoardSquare(row = 0, col = 6)
        val g8Center = BoardGeometry.squareCenter(g8)
        val scene = Board3DScene(
            pieces = listOf(
                Piece3DInstance(PieceKind.KING, PieceColor.WHITE, e1, BoardGeometry.squareCenter(e1), 0f),
                Piece3DInstance(PieceKind.KNIGHT, PieceColor.BLACK, g8, Vec3(g8Center.x, 0.25f, g8Center.z), 180f),
            ),
            sideToMove = PieceColor.WHITE,
            highlightedSquares = listOf(HighlightedSquare(e1, HighlightTone.GOOD)),
        )

        val fixture = projectRoot().resolve("threejs-renderer/test/fixtures/scene-v1.txt")
        assertEquals(Files.readString(fixture).trim(), scene.encode())
    }

    @Test
    fun ordinalsMatchRendererTables() {
        // Mirrors PIECE_KINDS and HIGHLIGHT_TONES in scene-contract.js. Append-only on both sides.
        assertEquals(listOf("KING", "QUEEN", "ROOK", "BISHOP", "KNIGHT", "PAWN"), PieceKind.entries.map { it.name })
        assertEquals(listOf("NEUTRAL", "GOOD", "INACCURATE", "BAD"), HighlightTone.entries.map { it.name })
    }

    private fun projectRoot(): Path {
        var dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir.parent != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        return dir
    }
}
