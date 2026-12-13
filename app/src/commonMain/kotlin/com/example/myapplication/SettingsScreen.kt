package com.example.myapplication

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.myapplication.board3d.Board3DSupport
import com.example.myapplication.explorer.RatingBand
import com.example.myapplication.persistence.LocalAppSettings
import com.example.myapplication.persistence.Opponent
import com.example.myapplication.persistence.Web3DRenderer
import game.app.generated.resources.Res
import game.app.generated.resources.board_3d_toggle_label
import org.jetbrains.compose.resources.stringResource

/**
 * Settings screen. Holds the engine-difficulty selector and the 3D-board on/off toggle, both reading
 * and writing [com.example.myapplication.persistence.AppSettings] via [LocalAppSettings]. The
 * persisted theme selector was removed (theme now always follows the system dark-mode setting).
 *
 * The 3D toggle is only shown when a [Board3DSupport] backend is available (`board3D != null`);
 * platforms without one never show a dead control. Toggling it writes to `AppSettings.board3DEnabled`,
 * which `GameScreen` observes and translates into the 3D surface mount/teardown choreography.
 *
 * Difficulty is always visible. For Stockfish it applies to the engine on every
 * platform (the CPU fallback ignores it, but the setting persists for when an engine is attached).
 * `AppRoot` bridges the setting to the VM's `setEngineDifficulty`, which applies it to the attached
 * engine.
 *
 * Where the build runs Maia-3 (`maiaAvailable`), an Opponent choice appears, with Maia selected unless
 * the user picked Stockfish. The same difficulty list sets Maia's strength; each level shows the
 * rating band it plays like. Without Maia there is no Opponent choice.
 *
 * The AI features switch (`AppSettings.aiFeaturesEnabled`) sits above the Move Coach switch, which
 * is disabled while it is off. Its note is [aiFeaturesNote], built from [cloudAiFeatures] and
 * [rulesModel] so it names only what this build has. `AppRoot` applies the switch.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    board3D: Board3DSupport? = null,
    /** Opens the open-source licences screen. Null hides the row (previews, Compose UI tests). */
    onOpenLicenses: (() -> Unit)? = null,
    extraSettings: (@Composable () -> Unit)? = null,
    /**
     * Whether this build can run Maia-3 (every target with a Maia runtime). Without it the Opponent choice is not
     * shown at all, and Stockfish's difficulty is the only strength control.
     */
    maiaAvailable: Boolean = false,
    /** Shown only on Web, where Filament and Three.js are both available. */
    webRendererChoice: Boolean = false,
    /** Whether this build has the cloud pair, Opening Explainer and Position Chat (not the web). */
    cloudAiFeatures: Boolean = false,
    /** Whether Rules Q&A has a model behind it (Android, iOS), rather than the rulebook alone. */
    rulesModel: Boolean = false,
) {
    val settings = LocalAppSettings.current
        ?: error("SettingsScreen requires AppSettings. Render it under AppRoot.")
    val board3DEnabled by settings.board3DEnabled.collectAsState()
    val web3DRenderer by settings.web3DRenderer.collectAsState()
    val engineDifficulty by settings.engineDifficulty.collectAsState()
    val aiFeaturesEnabled by settings.aiFeaturesEnabled.collectAsState()
    val aiCoachEnabled by settings.aiCoachEnabled.collectAsState()

    val opponent by settings.opponent.collectAsState()
    val playsMaia = maiaAvailable && opponent == Opponent.MAIA

    SubScreenScaffold(title = "Settings", onBack = onBack) {
        extraSettings?.invoke()
        if (maiaAvailable) {
            Text(
                text = "Opponent",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
            Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                ChoiceRow("Maia-3: plays like a person at your level", playsMaia, "settings_opponent_maia") {
                    settings.setOpponent(Opponent.MAIA)
                }
                ChoiceRow("Stockfish", !playsMaia, "settings_opponent_stockfish") {
                    settings.setOpponent(Opponent.STOCKFISH)
                }
            }
            if (playsMaia) {
                Text(
                    "Hints and move coaching still come from Stockfish.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("settings_maia_note"),
                )
            }
        }
        Text(
            text = "Engine difficulty",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = if (maiaAvailable) 16.dp else 8.dp, bottom = 4.dp)
        )
        Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
            EngineDifficulty.entries.forEach { level ->
                val name = level.name.lowercase().replaceFirstChar { it.titlecase() }
                ChoiceRow(
                    // With Maia, say what each level means: the rating band it plays like.
                    label = if (playsMaia) "$name (plays like ${RatingBand.forDifficulty(level).label})" else name,
                    selected = engineDifficulty == level,
                    testTag = "settings_difficulty_${level.name}",
                ) { settings.setEngineDifficulty(level) }
            }
        }

        Text(
            text = "Player Side",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )
        val playerSide by settings.playerSide.collectAsState()
        Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
            listOf("WHITE", "BLACK").forEach { side ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = playerSide == side,
                            role = Role.RadioButton,
                            onClick = { settings.setPlayerSide(side) },
                        )
                        .padding(vertical = 4.dp)
                        .testTag("settings_player_side_${side.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(
                        selected = playerSide == side,
                        onClick = null,
                    )
                    Text(side.lowercase().replaceFirstChar { it.titlecase() })
                }
            }
        }

        Text(
            text = "AI features",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )
        SwitchRow(
            label = "Use AI features",
            checked = aiFeaturesEnabled,
            testTag = "settings_ai_features",
            onCheckedChange = settings::setAiFeaturesEnabled,
        )
        Text(
            aiFeaturesNote(cloudFeatures = cloudAiFeatures, rulesModel = rulesModel),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("settings_ai_features_note"),
        )
        // Under the switch above: disabled, and shown off, while AI features are off, but it keeps its
        // own stored value for when they come back on.
        SwitchRow(
            label = "Enable AI Move Coach",
            checked = aiCoachEnabled && aiFeaturesEnabled,
            enabled = aiFeaturesEnabled,
            testTag = "settings_ai_coach",
            onCheckedChange = settings::setAiCoachEnabled,
        )

        if (board3D != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 4.dp)
                    .testTag("settings_board_3d"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Switch(
                    checked = board3DEnabled,
                    onCheckedChange = settings::setBoard3DEnabled,
                )
                Text(stringResource(Res.string.board_3d_toggle_label))
            }
        }

        if (webRendererChoice) {
            Text(
                text = "Web 3D renderer",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
            )
            Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                ChoiceRow("Filament", web3DRenderer == Web3DRenderer.FILAMENT, "settings_web_renderer_filament") {
                    settings.setWeb3DRenderer(Web3DRenderer.FILAMENT)
                }
                ChoiceRow("Three.js", web3DRenderer == Web3DRenderer.THREE_JS, "settings_web_renderer_threejs") {
                    settings.setWeb3DRenderer(Web3DRenderer.THREE_JS)
                }
            }
            Text(
                "Desktop Chrome checks: Filament used less whole-page JS heap (~35 MB vs ~77 MB) and showed the board sooner (~1.1 s vs ~1.3 s). Both ran near 60 fps; GPU/Wasm memory and mobile performance were not measured.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (onOpenLicenses != null) {
            HorizontalDivider(modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
            TextButton(
                onClick = onOpenLicenses,
                modifier = Modifier.fillMaxWidth().testTag("settings_licenses"),
            ) {
                Text("Open-source licences")
            }
        }
    }
}

/**
 * The line under the AI features switch: what it covers on this build, what turning it off
 * changes, and what it leaves alone. Built from what the build has so it never names a feature the
 * user cannot see (the web build has no Chat, desktop no Rules model).
 */
internal fun aiFeaturesNote(cloudFeatures: Boolean, rulesModel: Boolean): String {
    val covered = buildList {
        add("the move coach")
        if (cloudFeatures) {
            add("opening explanations")
            add("position chat")
        }
        if (rulesModel) add("model-written rules answers")
    }
    val whenOff = buildList {
        if (cloudFeatures) add("nothing is sent to the coach server")
        if (rulesModel) add("rules answers come straight from the rulebook")
    }
    return buildString {
        append("Covers ").append(covered.joinAsList()).append('.')
        if (whenOff.isNotEmpty()) {
            append(" When off, ").append(whenOff.joinAsList()).append('.')
        }
        append(" Your opponent and hints are not affected.")
    }
}

private fun List<String>.joinAsList(): String = when (size) {
    0 -> ""
    1 -> single()
    else -> dropLast(1).joinToString(", ") + " and " + last()
}

/** A whole-row switch: the label is part of the touch target, and [enabled] greys out both. */
@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    testTag: String,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(
            label,
            color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    testTag: String,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(vertical = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Text(label)
    }
}
