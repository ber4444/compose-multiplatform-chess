package com.example.myapplication.persistence

import com.example.myapplication.MoveAssessor
import com.example.myapplication.MoveRecord
import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A finished game saved to the Game History (Phase 3). Built from a [com.example.myapplication.PgnTags]
 * + serialized PGN movetext at game end and listed on the History screen.
 *
 * - [id] is derived from the save timestamp (+ a counter on collision) — `commonMain` has no UUID,
 *   and a monotonic-ish timestamp id is all that's needed to key a LazyColumn.
 * - [pgn] is the full PGN string (tags + movetext + result); that's what "Share" ships and what the
 *   detail view shows verbatim.
 * - [playerSide] is `"WHITE"` or `"BLACK"` — a plain string, mirroring `AppSettings.playerSide`,
 *   rather than the `Set` enum (which is not `@Serializable`). Additive with a default, so blobs
 *   saved before the player-side setting shipped still deserialize; `"WHITE"` matches the only side
 *   selectable at that time, so the default is also correct for that old data, not just safe.
 *   Consumed by [GameHistoryBackfiller][com.example.myapplication.persistence.GameHistoryBackfiller]
 *   and habit aggregation (`:app`'s `habits` package) to know which colour's moves in [moveRecords]
 *   belong to the human — even-index plies are White's, and White is only the player when this says
 *   so.
 */
@Serializable
data class SavedGame(
    val id: String,
    val savedAtEpochMillis: Long,
    val result: String,        // "1-0" etc.
    val white: String,
    val black: String,
    val moveCount: Int,
    val pgn: String,
    val moveRecords: List<MoveRecord> = emptyList(),
    val lichessGameId: String? = null,
    val playerSide: String = "WHITE",
)

/**
 * Persists the list of [SavedGame]s to the russhwolf [Settings] backend as one JSON blob, exposing
 * a [StateFlow] for the History screen. Newest first; capped at [MAX_GAMES] (oldest dropped).
 *
 * Like [CurrentGameStore], the blob lives under a **versioned** key (`game_history.v1`) and [load]
 * is tolerant — corrupt JSON yields an empty list rather than crashing. `ignoreUnknownKeys` keeps
 * older blobs readable after a [SavedGame] field is added.
 */
class GameHistoryRepository(
    private val settings: Settings,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val _games = MutableStateFlow(load())
    val games: StateFlow<List<SavedGame>> get() = _games

    /** Prepends [game], persists, and updates the flow. Drops the oldest entry past the cap. */
    fun add(game: SavedGame) {
        val previous = _games.value
        val games = game.lichessGameId?.let { id -> previous.filterNot { it.lichessGameId == id } } ?: previous
        val updated = (listOf(game) + games).take(MAX_GAMES)
        persist(updated)
    }

    /** Updates an existing game by id, persists, and updates the flow. */
    fun update(game: SavedGame) {
        val updated = _games.value.map { if (it.id == game.id) game else it }
        persist(updated)
    }

    /** Removes the game with [id] (if present), persists, and updates the flow. */
    fun delete(id: String) {
        val updated = _games.value.filterNot { it.id == id }
        persist(updated)
    }

    private fun persist(games: List<SavedGame>) {
        settings.putString(KEY, json.encodeToString(ListSerializer(SavedGame.serializer()), games))
        _games.value = games
    }

    private fun load(): List<SavedGame> =
        settings.getStringOrNull(KEY)?.let {
            runCatching { json.decodeFromString(ListSerializer(SavedGame.serializer()), it) }
                .getOrNull()
        }
            // Games saved while playing Black were graded as if White had moved, so habits never
            // saw a Black mistake. Re-graded on read rather than rewritten: it is exact, cheap, and
            // a no-op on every record that was already right. See MoveAssessor.regrade.
            ?.map { game -> game.copy(moveRecords = game.moveRecords.map(MoveAssessor::regrade)) }
            ?: emptyList()

    companion object {
        const val KEY = "game_history.v1"
        const val MAX_GAMES = 200
    }
}
