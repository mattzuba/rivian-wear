package dev.zuba.rivian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.RadioButtonDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.AccentStore
import kotlinx.coroutines.launch

/**
 * Picks the accent. Choosing one stores it and does nothing else: the screens and the tile
 * redraw in it, and no read or command follows.
 */
@Composable
fun AccentScreen(accents: AccentStore) {
    // Null until the stored choice has been read, so no row is marked as chosen by guesswork.
    val current by accents.accent.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()
    // The chosen row is marked by the radio control, in that row's own color once the theme
    // follows. Its container stays neutral, where the default is a tint unrelated to the accent.
    val colors = RadioButtonDefaults.radioButtonColors(
        selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        selectedContentColor = MaterialTheme.colorScheme.onSurface,
    )

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize().selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "title") { Text("Accent color", style = MaterialTheme.typography.titleSmall) }
            items(Accent.entries.size, key = { Accent.entries[it].name }) { index ->
                val accent = Accent.entries[index]
                RadioButton(
                    selected = accent == current,
                    onSelect = { scope.launch { accents.set(accent) } },
                    modifier = Modifier.fillMaxWidth(),
                    colors = colors,
                    icon = { AccentSwatch(Color(accent.argb)) },
                    label = { Text(accent.label) },
                )
            }
        }
    }
}

/** A dot of the color itself, so a name is never the only way to tell two accents apart. */
@Composable
internal fun AccentSwatch(color: Color) {
    Box(Modifier.size(20.dp).background(color, CircleShape))
}
