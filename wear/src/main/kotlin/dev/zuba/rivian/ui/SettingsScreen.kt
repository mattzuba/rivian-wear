package dev.zuba.rivian.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.AppContainer
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.DisconnectResult
import kotlinx.coroutines.launch

/** Server, sign-in, a read-only connection test, disconnect, and the accent color. */
@Composable
fun SettingsScreen(
    container: AppContainer,
    viewModel: MainViewModel,
    accent: Accent,
    extraLabel: String?,
    onSetup: () -> Unit,
    onExtra: () -> Unit,
    onAccent: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    var server by remember { mutableStateOf<String?>(null) }
    var tested by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var backgroundRefresh by remember { mutableStateOf<Boolean?>(null) }
    var controls by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()

    LaunchedEffect(state.needsSetup) { server = container.session.server() }
    LaunchedEffect(Unit) { if (container.sync.available) backgroundRefresh = container.sync.isEnabled() }
    LaunchedEffect(server) { if (container.commands.available) controls = container.commands.isEnabled() }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { Text("Server", style = MaterialTheme.typography.titleSmall) }
            item {
                Text(
                    text = server ?: "Not set up",
                    color = if (server != null) Secondary else Amber,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Button(
                    onClick = onSetup,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (server == null) "Set up" else "Reconnect") },
                )
            }
            if (server != null) {
                item {
                    FilledTonalButton(
                        onClick = { tested = true; viewModel.refresh() },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                        // A connection test is one ordinary read of the snapshot.
                        secondaryLabel = if (tested && !working) ({ Text(if (state.lastReadWarning) state.status.text else "Connected") }) else null,
                        label = { Text(if (working) "Testing…" else "Test connection") },
                    )
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                // Drop any tracked command and every outstanding tile tap before clearing the server.
                                container.coordinator.reset()
                                container.tokens.clear()
                                val result = container.session.disconnect()
                                server = null
                                notice = when (result) {
                                    DisconnectResult.CLEAN -> "Disconnected. This watch's access was removed."
                                    DisconnectResult.REVOCATION_UNCONFIRMED ->
                                        "Disconnected here, but Home Assistant couldn't be reached. To finish, open your " +
                                            "Home Assistant profile, Security, and delete this watch under Refresh tokens."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Disconnect") },
                    )
                }
            }
            val refreshOn = backgroundRefresh
            if (server != null && refreshOn != null) {
                item {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                container.sync.setEnabled(!refreshOn)
                                backgroundRefresh = container.sync.isEnabled()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        secondaryLabel = { Text(if (refreshOn) "On · about every 15 min" else "Off") },
                        label = { Text("Background refresh") },
                    )
                }
            }
            val controlsOn = controls
            if (server != null && controlsOn != null) {
                item {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                // Whatever was drawn or in flight under the old setting is dropped first.
                                container.coordinator.reset()
                                container.tokens.clear()
                                container.commands.setEnabled(!controlsOn)
                                controls = container.commands.isEnabled()
                                notice = if (controls == true) {
                                    "Controls are on. Only the actions you allowed in Home Assistant appear, " +
                                        "and only with fresh data on an unlocked watch."
                                } else {
                                    "Controls are off. This watch only reads."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        secondaryLabel = { Text(if (controlsOn) "On" else "Off · read-only") },
                        label = { Text("Vehicle controls") },
                    )
                }
            }
            notice?.let { text ->
                item { Text(text, color = Amber, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
            }
            item {
                FilledTonalButton(
                    onClick = onAccent,
                    modifier = Modifier.fillMaxWidth(),
                    icon = { AccentSwatch(Color(accent.argb)) },
                    secondaryLabel = { Text(accent.label) },
                    label = { Text("Accent color") },
                )
            }
            if (extraLabel != null) {
                item { FilledTonalButton(onClick = onExtra, modifier = Modifier.fillMaxWidth(), label = { Text(extraLabel) }) }
            }
        }
    }
}
