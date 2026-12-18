package dev.zuba.rivian.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.Press

/**
 * Asks before anything that unlocks or moves part of the vehicle. Opening this screen sends
 * nothing; only the confirm button does, and what it offers is recomputed from a read made
 * when the screen opened. If the state has moved on, there is simply nothing to confirm.
 */
@Composable
fun ConfirmScreen(viewModel: MainViewModel, control: ControlId?, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val listState = rememberScalingLazyListState()

    LaunchedEffect(control) { viewModel.refresh() }

    // After the confirm button is pressed, stay here (button disabled) until the request has
    // been sent or refused, then leave. By then the tile and details already show the outcome.
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(submitted, working) { if (submitted && !working) onDone() }

    val ui = state.controls.firstOrNull { it.id == control }
    val press = ui?.press as? Press.Confirm

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (ui != null && press != null) {
                item { Text(press.title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
                item { Text(press.detail, color = Secondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
                item {
                    Button(
                        onClick = {
                            viewModel.press(ui.id, press.action, confirmed = true)
                            submitted = true
                        },
                        enabled = !working && !submitted,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("${ui.verb.orEmpty()} ${ui.name.lowercase()}".trim().replaceFirstChar(Char::uppercase)) },
                    )
                }
                item {
                    FilledTonalButton(onClick = onDone, enabled = !submitted, modifier = Modifier.fillMaxWidth(), label = { Text("Cancel") })
                }
            } else {
                item {
                    Text(
                        text = if (working) "Checking…" else ui?.let { "${it.name} · ${it.stateLabel}" } ?: "Not available",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                if (!working) {
                    item {
                        Text(
                            text = ui?.note ?: state.controlsNote ?: "Nothing to confirm right now.",
                            color = Secondary,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                item {
                    FilledTonalButton(onClick = onDone, modifier = Modifier.fillMaxWidth(), label = { Text("Back") })
                }
            }
        }
    }
}
