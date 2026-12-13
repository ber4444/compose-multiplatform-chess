package com.example.myapplication.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.myapplication.GameUiState
import com.example.myapplication.LocalKeyboardCompact
import com.example.myapplication.SubScreenScaffold

/**
 * Interactive position-chat screen. Renders each `token` event as it arrives; Stop cancels the
 * in-flight stream, Retry re-issues the last turn. The in-flight row is its own keyed item, so a
 * token arrival only recomposes that row, not the whole transcript.
 *
 * **The UI is incremental; the wire currently is not.** Measured against the deployment on
 * 2026-08-05, a turn arrives as one `token` event 10.9 s after the request, immediately followed by
 * `done` — the provider answers `stream: true` with a whole completion, so there is nothing for
 * this screen to reveal gradually. The per-token rendering is not dead code (the template composer
 * and any genuinely streaming provider do arrive in pieces) but do not describe the shipped
 * experience as token-by-token. See the
 * `chat-provider-oneshot` log line in `:server`.
 */
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    gameState: GameUiState,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    // Keep the latest message in view as tokens stream in, and when the keyboard opens and the
    // transcript shrinks to what is left above it. Re-entering an unchanged transcript preserves
    // the reader's restored scroll position instead of jumping back to the latest turn.
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val transcriptRevision = "${state.messages.lastOrNull()?.id}:${state.streaming}:${state.partialText.length}:${state.error}"
    var lastScrollRevision by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(transcriptRevision, imeOpen) {
        val transcriptChanged = lastScrollRevision != transcriptRevision
        lastScrollRevision = transcriptRevision
        val lastIndex = state.messages.size - 1 + if (state.streaming || state.error) 1 else 0
        if (lastIndex >= 0 && (transcriptChanged || imeOpen)) listState.animateScrollToItem(lastIndex)
    }

    SubScreenScaffold(
        title = "Position Chat",
        onBack = onBack,
        // The transcript is a LazyColumn that must own its own scrolling and give the input row a
        // weight-based bottom anchor; a scrollable scaffold would nest two scroll containers.
        scrollable = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Gone while the keyboard holds most of a short window, so the input row keeps its height.
            if (!LocalKeyboardCompact.current) {
                Text(
                    "Ask about the current position. Replies are grounded and cloud-streamed; Stop cancels.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            LazyColumn(
                state = listState,
                // Use weight(1f) instead of heightIn so the chat view pushes the input box to the bottom.
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("chat_transcript"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.messages, key = { it.id }, contentType = { it.role }) { message ->
                    MessageRow(message)
                }
                if (state.streaming) {
                    item(key = "__streaming__", contentType = "streaming") {
                        StreamingRow(state.displayPartialText, state.firstTokenReceived, state.streamingRoute)
                    }
                }
                if (state.error && !state.streaming) {
                    item(key = "__error__", contentType = "error") {
                        Text(
                            "Chat failed or was cancelled.",
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("chat_error"),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(MAX_INPUT_CHARS) },
                    label = { Text("Ask about the position") },
                    enabled = !state.streaming,
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("chat_input"),
                )
                if (state.streaming) {
                    OutlinedButton(
                        onClick = { viewModel.stop() },
                        modifier = Modifier.testTag("chat_stop_button"),
                    ) { Text("Stop") }
                } else if (state.canRetry) {
                    OutlinedButton(
                        onClick = { viewModel.retry(gameState) },
                        modifier = Modifier.testTag("chat_retry_button"),
                    ) { Text("Retry") }
                } else {
                    OutlinedButton(
                        onClick = {
                            if (input.isNotBlank()) {
                                viewModel.send(gameState, input)
                                input = ""
                            }
                        },
                        enabled = input.isNotBlank(),
                        modifier = Modifier.testTag("chat_send_button"),
                    ) { Text("Send") }
                }
            }
        }
    }
}

@Composable
private fun MessageRow(message: ChatMessage) {
    val tag = if (message.role == "user") "chat_user_message" else "chat_assistant_message"
    Column(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Text(
            text = if (message.role == "user") "You" else "Coach",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(text = message.text, style = MaterialTheme.typography.bodyMedium)
        // Only what the turn actually recorded: a missing route is unknown provenance, and
        // defaulting it to Cloud would credit the model for text it may not have written.
        val route = message.route
        if (message.role == "assistant" && route != null) {
            com.example.myapplication.ui.ProvenanceBadge(
                route = route,
                modifier = Modifier.testTag("chat_provenance")
            )
        }
    }
}

@Composable
private fun StreamingRow(
    partialText: String,
    firstTokenReceived: Boolean,
    route: com.example.ondeviceai.AiRoute?,
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("chat_streaming_row")) {
        Text("Coach", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        if (!firstTokenReceived) {
            // Typing indicator while awaiting the first token.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                Text("Thinking…")
            }
        } else {
            Text(partialText, style = MaterialTheme.typography.bodyMedium)
            // The route comes from the view model, not from this composable knowing chat is
            // cloud-only — same rule as every other badge call site.
            if (route != null) {
                com.example.myapplication.ui.ProvenanceBadge(
                    route = route,
                    modifier = Modifier.testTag("chat_provenance")
                )
            }
        }
    }
}

private const val MAX_INPUT_CHARS = 500
