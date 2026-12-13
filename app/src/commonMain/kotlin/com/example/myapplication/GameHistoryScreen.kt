package com.example.myapplication

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.explorer.HumanMoveExplorer
import com.example.myapplication.explorer.HumanMovesPanel
import com.example.myapplication.explorer.RatingBand
import com.example.myapplication.habits.HabitSummary
import com.example.myapplication.habits.HabitsManager
import com.example.myapplication.habits.habitsSection
import com.example.myapplication.persistence.GameHistoryRepository
import com.example.myapplication.persistence.SavedGame
import com.example.myapplication.share.PgnSharer

/**
 * Lists saved games (newest first) from [gameHistory]. Tapping a row opens an inline detail view
 * with the full PGN (selectable) and **Share** / **Delete** actions. Empty state when no games.
 *
 * When [habitsManager] is given and there is at least one saved game, the list opens with a
 * **Habits** section (cross-game patterns, B6/RAG-5) above the games it was computed from.
 *
 * Reached from [AppRoot] via `Screen.HISTORY`. The detail view is a local `selectedGame` state
 * rather than a new [Screen] value to keep history navigation shallow.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun GameHistoryScreen(
    gameHistory: GameHistoryRepository,
    pgnSharer: PgnSharer? = null,
    habitsManager: HabitsManager? = null,
    onBack: () -> Unit,
    extraHistory: (@Composable (List<SavedGame>, (SavedGame) -> Unit) -> Unit)? = null,
    humanMoves: HumanMoveExplorer? = null,
    humanMovesBand: RatingBand = RatingBand.R1400,
) {
    val games by gameHistory.games.collectAsState()
    val habits = habitsManager?.summaries?.collectAsState()?.value
    var selectedGameId by rememberSaveable { mutableStateOf<String?>(null) }
    // A game opened from [extraHistory] (Lichess archive, cloud saves) is not in [games], so it is
    // held as is rather than looked up by id.
    var extraGame by remember { mutableStateOf<SavedGame?>(null) }
    // Keep the grid's saveable scroll state alive while its detail replaces the grid.
    val gridState = rememberLazyGridState()

    val current = extraGame ?: games.firstOrNull { it.id == selectedGameId }
    val closeDetail = {
        selectedGameId = null
        extraGame = null
    }
    BackHandler(enabled = current != null) { closeDetail() }
    SubScreenScaffold(
        title = "Game History",
        onBack = { if (current == null) onBack() else closeDetail() },
        scrollable = current != null,
    ) {
        if (current == null) {
            GameHistoryList(
                games = games,
                habits = habits,
                pgnSharer = pgnSharer,
                gridState = gridState,
                onOpen = { selectedGameId = it.id },
                onDelete = { gameHistory.delete(it.id) },
                header = extraHistory?.let { extra -> { extra(games) { extraGame = it } } },
            )
        } else {
            GameHistoryDetail(
                game = current,
                pgnSharer = pgnSharer,
                humanMoves = humanMoves,
                humanMovesBand = humanMovesBand,
            )
        }
    }
}

@Composable
private fun GameHistoryList(
    games: List<SavedGame>,
    habits: List<HabitSummary>?,
    pgnSharer: PgnSharer?,
    gridState: LazyGridState,
    onOpen: (SavedGame) -> Unit,
    onDelete: (SavedGame) -> Unit,
    header: (@Composable () -> Unit)? = null,
) {
    if (games.isEmpty() && header == null) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "No saved games yet. Finish a game and tap “Save game” to add one.",
                modifier = Modifier.testTag("history_empty"),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }

    // Each row: date, result, players, move count. The whole card is selectable.
    LazyVerticalGrid(
        columns = GridCells.Adaptive(360.dp),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("history_list"),
    ) {
        // Null when this build has no habits manager; then the list is games only, as before.
        if (habits != null) habitsSection(habits)
        if (header != null) {
            item("history_sources") { header() }
            item("local_history_heading") {
                Text("On this device", modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.titleMedium)
                if (games.isEmpty()) Text("No local copies.", modifier = Modifier.padding(8.dp))
            }
        }
        items(games, key = { it.id }, contentType = { "saved_game" }) { game ->
            GameHistoryRow(
                game = game,
                canShare = pgnSharer != null,
                onOpen = { onOpen(game) },
                onShare = { pgnSharer?.share(game.pgn, "game-${game.result}.pgn") },
                onDelete = { onDelete(game) },
            )
        }
    }
}

@Composable
private fun GameHistoryRow(
    game: SavedGame,
    canShare: Boolean,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("history_row_${game.id}")
            .selectable(selected = false, onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                "${game.white} vs ${game.black}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Result: ${game.result}  •  ${game.moveCount} moves" +
                    if (game.lichessGameId != null) "  •  Lichess offline copy" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onOpen, modifier = Modifier.testTag("history_view_${game.id}")) {
                    Text("View")
                }
                if (canShare) {
                    Button(
                        onClick = onShare,
                        modifier = Modifier.testTag("history_share_${game.id}"),
                    ) { Text("Share") }
                }
                Button(
                    onClick = onDelete,
                    modifier = Modifier.testTag("history_delete_${game.id}"),
                ) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun GameHistoryDetail(
    game: SavedGame,
    pgnSharer: PgnSharer?,
    humanMoves: HumanMoveExplorer?,
    humanMovesBand: RatingBand,
) {
    val uriHandler = LocalUriHandler.current
    Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
        Text(
            "${game.white} vs ${game.black}  •  ${game.result}",
            style = MaterialTheme.typography.titleMedium,
        )
        // Null unless some source can answer (AppRoot decides), and a game saved without move records
        // (such as a Lichess archive copy) gets no panel, so neither case renders a panel that could
        // only say "unavailable".
        if (humanMoves != null && game.moveRecords.isNotEmpty()) {
            Spacer(modifier = Modifier.padding(6.dp))
            HumanMovesPanel(game.moveRecords, humanMoves, humanMovesBand)
        }
        Spacer(modifier = Modifier.padding(6.dp))
        // The PGN text. heightIn(min) keeps it scrollable/visible on small screens; the surfaceVariant
        // card makes the selectable text block visually distinct.
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Text(
                text = game.pgn,
                modifier = Modifier
                    .padding(12.dp)
                    .heightIn(min = 200.dp)
                    .testTag("history_detail_pgn"),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(modifier = Modifier.padding(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (pgnSharer != null) {
                Button(
                    onClick = { pgnSharer.share(game.pgn, "game-${game.result}.pgn") },
                    modifier = Modifier.testTag("history_detail_share"),
                ) { Text("Share PGN") }
            }
            game.lichessGameId?.let { id ->
                TextButton(onClick = { uriHandler.openUri("https://lichess.org/$id") }) {
                    Text("Replay on Lichess")
                }
            }
        }
    }
}
