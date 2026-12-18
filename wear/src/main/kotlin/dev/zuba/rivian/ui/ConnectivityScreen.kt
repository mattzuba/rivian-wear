package dev.zuba.rivian.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.domain.DetailRow

/**
 * The vehicle's Wi-Fi and cellular links, read-only. It draws the same view state as every
 * other screen and starts no read of its own: Details, where it is opened from, has just
 * read. Nothing here can send anything.
 */
@Composable
fun ConnectivityScreen(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberScalingLazyListState()
    val connectivity = state.connectivity

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "title") { Text("Connectivity", style = MaterialTheme.typography.titleMedium) }
            // A warning (stale vehicle data, Home Assistant offline) says how far to trust the rows.
            if (state.status.warning) {
                item(key = "status") { StatusRow(state.status.text, warning = true) }
            }
            if (connectivity == null) {
                item(key = "none") { Text("Not reported", color = Dim, style = MaterialTheme.typography.bodyMedium) }
            } else {
                section("Wi-Fi", connectivity.wifi)
                section("Cellular", connectivity.cellular)
            }
            item(key = "last-read") { LastReadRow(state.lastReadText, state.lastReadWarning) }
        }
    }
}

/** A heading and its rows, or nothing when the vehicle reported none of them. */
private fun ScalingLazyListScope.section(title: String, rows: List<DetailRow>) {
    if (rows.isEmpty()) return
    item(key = "section-$title") { Text(title, color = Secondary, style = MaterialTheme.typography.titleSmall) }
    items(rows.size, key = { "$title-" + rows[it].label }) { index -> DetailLine(rows[index]) }
}
