package com.example.myapplication.board3d

import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Animation frames must reach the piece nodes without going through composition. No GPU needed. */
class PieceTransformsTest {

    private val start = Board3DSceneMapper.fromFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
    private val writes = mutableListOf<Pair<Int, Vec3>>()
    private val transforms = PieceTransforms<Int>(ChessSetConventions.MAX_PIECES) { slot, position, _ ->
        writes += slot to position
    }.apply { repeat(ChessSetConventions.MAX_PIECES) { attach(it, it) } }

    @Test
    fun onlyTheMovedPieceIsWritten() {
        transforms.onComposed(start.look(), start)
        assertEquals(32, writes.size)
        writes.clear()

        transforms.onScene(start, start.look())
        assertTrue(writes.isEmpty(), "an unchanged scene must not request a frame")

        val lifted = start.copy(
            pieces = start.pieces.mapIndexed { i, p -> if (i == 5) p.copy(position = p.position.copy(y = 0.3f)) else p },
        )
        transforms.onScene(lifted, lifted.look())
        assertEquals(listOf(5 to lifted.pieces[5].position), writes)
    }

    @Test
    fun aSceneThatReassignsSlotsWaitsForComposition() {
        transforms.onComposed(start.look(), start)
        writes.clear()

        val fewer = start.copy(pieces = start.pieces.drop(1))
        transforms.onScene(fewer, fewer.look())
        assertTrue(writes.isEmpty(), "the nodes still show the old meshes")

        transforms.onComposed(fewer.look(), fewer)
        assertEquals(fewer.pieces[0].position, writes.first { it.first == 0 }.second)
    }

    @Test
    fun aRecreatedNodeIsWrittenAgain() {
        transforms.onComposed(start.look(), start)
        writes.clear()
        transforms.attach(3, 3)
        transforms.onComposed(start.look(), start)
        assertEquals(listOf(3 to start.pieces[3].position), writes)
    }

    @Test
    fun aSelectionBouncePublishesFramesButNoSnapshotState() {
        val renderer = AndroidSceneViewChessRenderer(ByteArray(0))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val heights = mutableSetOf<Float>()
        instrumentation.runOnMainSync {
            renderer.updatePosition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        }
        val look = renderer.boardLook
        var lookChanges = 0
        val square = start.pieces[5].square
        val observer = Snapshot.registerApplyObserver { _, _ -> lookChanges++ }
        try {
            instrumentation.runOnMainSync {
                Snapshot.sendApplyNotifications()
                lookChanges = 0
                renderer.sceneListener = { scene, _ -> heights += scene.pieces[5].position.y }
                renderer.setSelectedSquare(square)
            }
            Thread.sleep(400)
            instrumentation.runOnMainSync { Snapshot.sendApplyNotifications() }
        } finally {
            observer.dispose()
            instrumentation.runOnMainSync { renderer.dispose() }
        }
        assertTrue(heights.size > 3, "expected a bounce, saw $heights")
        assertEquals(look, renderer.boardLook)
        assertEquals(0, lookChanges)
    }
}
