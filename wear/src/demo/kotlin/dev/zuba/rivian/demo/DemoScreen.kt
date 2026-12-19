package dev.zuba.rivian.demo

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.AppContainer
import kotlinx.coroutines.launch

/**
 * Picks which fictional situation the demo shows. It lives in the app, outside the tile, and
 * only rearranges pretend data: none of these buttons is a vehicle command.
 */
@Composable
fun DemoScreen(backend: DemoBackend, container: AppContainer) {
    val settings by backend.currentSettings.collectAsStateWithLifecycle()
    val sent by backend.sentCommands.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()

    /** Every change starts from a clean slate: no tracked command, no outstanding tile taps. */
    fun change(block: suspend () -> Unit) {
        scope.launch {
            container.coordinator.reset()
            container.tokens.clear()
            block()
            container.requestTileUpdate()
        }
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { Text("Demo scenarios", style = MaterialTheme.typography.titleSmall) }
            item {
                Text(
                    text = "Pretend commands sent: ${sent.size}",
                    color = Color(0xFF8A8983),
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            DemoScenarios.all.groupBy { it.group }.forEach { (group, scenarios) ->
                item { Text(group, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium) }
                items(scenarios.size) { index ->
                    val scenario = scenarios[index]
                    val selected = scenario.id == settings.scenarioId
                    if (selected) {
                        Button(
                            onClick = { change { backend.selectScenario(scenario.id) } },
                            modifier = Modifier.fillMaxWidth(),
                            secondaryLabel = { Text("Selected") },
                            label = { Text(scenario.title) },
                        )
                    } else {
                        FilledTonalButton(
                            onClick = { change { backend.selectScenario(scenario.id) } },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(scenario.title) },
                        )
                    }
                }
            }

            item { Text("Simulate", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium) }
            item {
                FilledTonalButton(
                    onClick = { change { backend.closeFrunkByHand() } },
                    modifier = Modifier.fillMaxWidth(),
                    secondaryLabel = { Text("Seen on the next read") },
                    label = { Text("Close frunk by hand") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = { change { backend.setWatchSecure(!settings.watchSecure) } },
                    modifier = Modifier.fillMaxWidth(),
                    secondaryLabel = { Text(if (settings.watchSecure) "Secured and unlocked" else "Locked or no screen lock") },
                    label = { Text("Watch security") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val next = DemoSignIn.entries[(settings.signIn.ordinal + 1) % DemoSignIn.entries.size]
                        change { backend.setSignInOutcome(next) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    secondaryLabel = { Text(settings.signIn.label) },
                    label = { Text("Phone sign-in") },
                )
            }
        }
    }
}
