package com.example.myapplication.persistence

import com.example.myapplication.GameSnapshot
import com.example.myapplication.FenConverter
import com.example.myapplication.MoveAssessment
import com.example.myapplication.MoveClass
import com.example.myapplication.MoveRecord
import com.russhwolf.settings.PreferencesSettings
import java.util.UUID
import java.util.prefs.Preferences
import kotlin.io.path.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The desktop store itself, on real files: `MapSettings` has no size limit, so it can't catch #276. */
class DesktopSettingsTest {

    private val temp = createTempDirectory("chess-settings")
    private val directory = temp.resolve("chess")
    private val legacyNode = "chess-test-${UUID.randomUUID()}"

    /** A new instance over the same files, as after a restart. */
    private fun open() = fileSettings(directory, legacyNode)

    @AfterTest
    fun cleanUp() {
        temp.toFile().deleteRecursively()
        with(Preferences.userRoot()) {
            if (nodeExists(legacyNode)) node(legacyNode).removeNode()
        }
    }

    private fun records(plies: Int) = List(plies) { ply ->
        MoveRecord(
            uci = "g1f3",
            san = "Nf3",
            fenAfter = "r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 ${ply / 2 + 1}",
            cpAfter = 35,
            assessment = MoveAssessment(35, 35, 35, 0, MoveClass.BEST, listOf("develops-piece")),
        )
    }

    private fun game(id: String, plies: Int) = SavedGame(
        id = id, savedAtEpochMillis = 1, result = "1-0", white = "Player", black = "Maia-3",
        moveCount = plies / 2, pgn = "1. Nf3", moveRecords = records(plies),
    )

    @Test
    fun `a 120-ply autosave survives a restart`() {
        val snapshot = GameSnapshot(fen = FenConverter.STARTING_FEN, moveHistory = records(120))
        CurrentGameStore(open()).save(snapshot)
        assertEquals(snapshot, CurrentGameStore(open()).load())
    }

    @Test
    fun `a history of long games survives a restart, and so does deleting one`() {
        val history = GameHistoryRepository(open())
        val games = List(5) { game(id = "$it", plies = 120) }
        games.forEach(history::add)
        assertEquals(games.reversed(), GameHistoryRepository(open()).games.value)

        history.delete("2")
        assertEquals(listOf("4", "3", "1", "0"), GameHistoryRepository(open()).games.value.map { it.id })
    }

    @Test
    fun `the first run takes over the old preferences`() {
        val legacy = Preferences.userRoot().node(legacyNode)
        AppSettings(PreferencesSettings(legacy)).apply {
            setBoard3DEnabled(false)
            setPlayerSide("BLACK")
            setOpponent(Opponent.STOCKFISH)
        }
        GameHistoryRepository(PreferencesSettings(legacy)).add(game("old", plies = 10))

        val settings = AppSettings(open())
        assertFalse(settings.board3DEnabled.value)
        assertEquals("BLACK", settings.playerSide.value)
        assertEquals(Opponent.STOCKFISH, settings.opponent.value)
        assertEquals("old", GameHistoryRepository(open()).games.value.single().id)
    }

    @Test
    fun `the old preferences are taken over once only`() {
        Preferences.userRoot().node(legacyNode).put(CurrentGameStore.KEY, "old game")
        val settings = open()
        assertEquals("old game", settings.getStringOrNull(CurrentGameStore.KEY))

        // Otherwise a finished or abandoned game would come back on the next launch.
        settings.remove(CurrentGameStore.KEY)
        assertNull(open().getStringOrNull(CurrentGameStore.KEY))
    }

    @Test
    fun `an interrupted takeover starts over`() {
        Preferences.userRoot().node(legacyNode).put("key", "whole value")
        temp.resolve("chess.tmp").createDirectory().resolve("key").writeText("whole va")
        assertEquals("whole value", open().getStringOrNull("key"))
    }

    @Test
    fun `a fresh install doesn't create the old preferences`() {
        open().putString("key", "value")
        assertFalse(Preferences.userRoot().nodeExists(legacyNode))
    }

    @Test
    fun `a write cut short by a crash leaves the previous value`() {
        open().putString("key", "previous")
        directory.resolve("key.tmp").writeText("ne")
        val settings = open()
        assertEquals("previous", settings.getStringOrNull("key"))
        assertEquals(setOf("key"), settings.keys)
    }

    @Test
    fun `a failed write doesn't throw, block other keys or get lost`() {
        val settings = open()
        // A directory where the temporary file goes makes this one key impossible to write.
        val obstacle = directory.resolve("history.tmp").createDirectory()
        settings.putString("history", "games")
        settings.putString("autosave", "move 1")
        assertEquals("move 1", open().getStringOrNull("autosave"))
        assertNull(open().getStringOrNull("history"))

        obstacle.deleteExisting()
        settings.putString("autosave", "move 2")
        assertEquals("games", open().getStringOrNull("history"))
    }

    @Test
    fun `an unusable data directory falls back to the old preferences`() {
        directory.writeText("a file, not a directory")
        open().putString("key", "value")
        assertEquals("value", open().getStringOrNull("key"))
        assertEquals("value", Preferences.userRoot().node(legacyNode).get("key", null))
    }

    @Test
    fun `the data directory follows the platform`() {
        val mac = appDataDirectory("Mac OS X", "/Users/me", xdgDataHome = null)
        assertEquals(Path("/Users/me/Library/Application Support/io.github.ber4444.chess"), mac)
        val linuxDefault = Path("/home/me/.local/share/io.github.ber4444.chess")
        assertEquals(linuxDefault, appDataDirectory("Linux", "/home/me", xdgDataHome = null))
        assertEquals(linuxDefault, appDataDirectory("Linux", "/home/me", xdgDataHome = ""))
        assertEquals(Path("/data/io.github.ber4444.chess"), appDataDirectory("Linux", "/home/me", "/data"))
    }
}
