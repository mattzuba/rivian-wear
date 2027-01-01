package dev.zuba.rivian.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.R
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.ControlUi
import dev.zuba.rivian.domain.DetailRow
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.StatusLine
import dev.zuba.rivian.domain.TiresUi
import dev.zuba.rivian.tile.drawable

@Composable
fun DetailsScreen(
    viewModel: MainViewModel,
    banner: String?,
    onConfirm: (ControlId) -> Unit,
    onSetup: () -> Unit,
    onSettings: () -> Unit,
    onConnectivity: () -> Unit,
    onDoors: () -> Unit,
    onTires: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val command by viewModel.commandStatus.collectAsStateWithLifecycle()
    val listState = rememberScalingLazyListState()
    val view = LocalView.current

    // Opening details is an explicit request for current data: one foreground read.
    LaunchedEffect(Unit) { viewModel.refresh() }

    // Success haptics only when a read has actually shown the target state.
    LaunchedEffect(command) {
        if (command is CommandStatus.Observed) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Every row has a fixed key. Rows come and go as reads land (a message, a note, a
            // detail the car stopped reporting); without keys the list re-anchors by position
            // and jumps under the finger.
            if (banner != null) {
                item(key = "banner") { Text(banner, color = Amber, style = MaterialTheme.typography.labelSmall) }
            }
            item(key = "headline") {
                Text(
                    text = state.headline,
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { contentDescription = state.contentDescription },
                )
            }
            item(key = "status") { StatusRow(state.status) }

            if (state.needsSetup) {
                item(key = "setup") {
                    Button(onClick = onSetup, modifier = Modifier.fillMaxWidth(), label = { Text("Set up") })
                }
            } else {
                if (message != null) {
                    item(key = "message") { Text(message.orEmpty(), color = Amber, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
                }
                items(state.controls.size, key = { "control-" + state.controls[it].id.name }) { index ->
                    val control = state.controls[index]
                    ControlButton(
                        control = control,
                        enabled = !working,
                        onPress = {
                            when (val press = control.press) {
                                is Press.OneTap -> viewModel.press(control.id, press.action, confirmed = false)
                                is Press.Confirm -> onConfirm(control.id)
                                Press.None -> Unit
                            }
                        },
                    )
                }
                state.controlsNote?.let { note ->
                    item(key = "note") { Text(note, color = Dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
                }
                // Shown only when the Home Assistant package reports at least one door. Looks the same
                // whatever is open: that is a state, not a warning.
                state.doors?.let { doors ->
                    item(key = "doors") {
                        FilledTonalButton(
                            onClick = onDoors,
                            modifier = Modifier.fillMaxWidth(),
                            icon = { Icon(painter = painterResource(R.drawable.ic_door), contentDescription = null) },
                            secondaryLabel = { Text(doors.summary) },
                            label = { Text("Doors") },
                        )
                    }
                }
                // Shown only when the Home Assistant package reports something about the tires.
                state.tires?.let { tires ->
                    item(key = "tires") {
                        FilledTonalButton(
                            onClick = onTires,
                            modifier = Modifier.fillMaxWidth(),
                            // Takes the accent like the controls' icons above; a warning is in the line below the name.
                            icon = { Icon(painter = painterResource(R.drawable.ic_tire), contentDescription = null) },
                            secondaryLabel = { TiresSummary(tires) },
                            label = { Text("Tires") },
                        )
                    }
                }
                items(state.details.size, key = { "detail-" + state.details[it].label }) { index ->
                    DetailLine(state.details[index])
                }
                item(key = "last-read") { LastReadRow(state.lastReadText, state.lastReadWarning) }
                item(key = "refresh") {
                    FilledTonalButton(
                        onClick = { viewModel.clearMessage(); viewModel.refresh() },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (working) "Refreshing…" else "Refresh") },
                    )
                }
            }
            // Shown only when the Home Assistant package reports something about the vehicle's links.
            state.connectivity?.let { connectivity ->
                item(key = "connectivity") {
                    FilledTonalButton(
                        onClick = onConnectivity,
                        modifier = Modifier.fillMaxWidth(),
                        secondaryLabel = { Text(connectivity.summary) },
                        label = { Text("Connectivity") },
                    )
                }
            }
            item(key = "settings") {
                FilledTonalButton(onClick = onSettings, modifier = Modifier.fillMaxWidth(), label = { Text("Settings") })
            }
        }
    }
}

/** A label and its value on one line. */
@Composable
internal fun DetailLine(row: DetailRow) {
    Row(modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(row.label, color = Secondary, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        // The value takes what the label leaves and stays against the right edge,
        // so one too long for the line wraps there instead of touching the label.
        Text(
            text = row.value,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

/** When Home Assistant was last read, amber when that is too long ago or the last try failed. */
@Composable
internal fun LastReadRow(text: String, warning: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(R.drawable.ic_refresh),
            contentDescription = null,
            tint = if (warning) Amber else Dim,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = text,
            color = if (warning) Amber else Dim,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.semantics { contentDescription = "Last read from Home Assistant $text" },
        )
    }
}

/** The status line, in one or two lines like on the tile. A warning is marked with an icon as well as color. */
@Composable
internal fun StatusRow(status: StatusLine) {
    @Composable fun Line(text: String) = Text(
        text = text,
        color = if (status.warning) Amber else Secondary,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        // Read as one thing, and in words where there are words for it.
        modifier = if (status.spoken == status.text) Modifier.semantics(mergeDescendants = true) {}
        else Modifier.clearAndSetSemantics { contentDescription = if (status.warning) "Warning. ${status.spoken}" else status.spoken },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (status.warning) {
                Icon(
                    painter = painterResource(R.drawable.ic_warning),
                    contentDescription = "Warning",
                    tint = Amber,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Line(status.parts.first())
        }
        status.parts.drop(1).forEach { Line(it) }
    }
}

/** The Tires button's second line. A warning from the vehicle is amber and carries the warning icon. */
@Composable
private fun TiresSummary(tires: TiresUi) {
    if (!tires.warning) {
        Text(tires.summary)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Not described: the words beside it already say what to do.
        Icon(
            painter = painterResource(R.drawable.ic_warning),
            contentDescription = null,
            tint = Amber,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(tires.summary, color = Amber)
    }
}

/** One control: observed state as icon and words, the available action as the secondary line. */
@Composable
private fun ControlButton(control: ControlUi, enabled: Boolean, onPress: () -> Unit) {
    val actionable = control.press !is Press.None && !control.busy
    val secondary = when {
        control.busy -> "Please wait"
        control.verb != null -> control.verb
        control.note != null -> control.note
        else -> "Status only"
    }
    val running = control.active
    Button(
        onClick = onPress,
        enabled = actionable && enabled,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = control.contentDescription },
        colors = if (running) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
        icon = { Icon(painter = painterResource(control.icon.drawable()), contentDescription = null) },
        secondaryLabel = { Text(secondary) },
        label = { Text("${control.name} · ${control.stateLabel}") },
    )
}
