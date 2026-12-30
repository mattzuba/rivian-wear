package dev.zuba.rivian.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.R
import dev.zuba.rivian.domain.TireUi
import dev.zuba.rivian.domain.TiresUi
import dev.zuba.rivian.domain.VehicleViewState
import kotlin.math.roundToInt

/** How far down the screen the drawing may reach. Lower, the round edge leaves too little width beside its rear wheels. */
private const val DRAWING_BOTTOM = 0.76f

/** The least height for the drawing: any shorter, and the labels at the front wheels could touch those at the rear. */
private const val DRAWING_LEAST = 0.46f

/**
 * The vehicle from above with each tire's pressure beside it, read-only. Like Connectivity it
 * draws the shared view state, starts no read of its own and can send nothing. The accent
 * color is not used, so the only color that stands out is a warning.
 */
@Composable
fun TiresScreen(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TiresContent(state)
}

@Composable
internal fun TiresContent(state: VehicleViewState) {
    val tires = state.tires
    OverheadPage(
        state = state,
        title = tires?.title ?: "Tires",
        pictureBottom = DRAWING_BOTTOM,
        pictureLeast = DRAWING_LEAST,
        picture = tires?.let { { height -> VehicleWithTires(it, Modifier.height(height).fillMaxWidth()) } },
    )
}

/** The drawing in the middle and each tire's label beside its wheel, level with the axle. */
@Composable
private fun VehicleWithTires(tires: TiresUi, modifier: Modifier) {
    val labelDensity = overheadLabelDensity()
    Layout(
        modifier = modifier,
        content = {
            VehicleDrawing(tires.body) { position -> if (tires.tires.any { it.position == position && it.warning }) Amber else Wheel }
            CompositionLocalProvider(LocalDensity provides labelDensity) { tires.tires.forEach { TireLabel(it) } }
        },
    ) { measurables, constraints ->
        val drawing = measurables.first().measure(Constraints.fixedHeight(constraints.maxHeight))
        val gap = 3.dp.roundToPx()
        val left = (constraints.maxWidth - drawing.width) / 2
        // A little less than the page's own margins allow: away from the middle the screen is narrower.
        val room = (left - gap - 4.dp.roundToPx()).coerceAtLeast(0)
        val labels = measurables.drop(1).map {
            // Words that do not fit on one line break, and then take no more than the longest one
            // needs. Left to itself the text would claim all the room, out to the round edge.
            val width = it.maxIntrinsicWidth(Constraints.Infinity).takeIf { wanted -> wanted <= room } ?: it.minIntrinsicWidth(Constraints.Infinity)
            it.measure(Constraints(maxWidth = width.coerceAtMost(room)))
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            drawing.place(left, 0)
            for ((tire, label) in tires.tires.zip(labels)) {
                val axle = constraints.maxHeight * axle(tires.body, tire.position) / DRAWING_HEIGHT
                // The vehicle's left is the screen's left, whichever way the language reads.
                val x = if (tire.position.isLeft) left - gap - label.width else left + drawing.width + gap
                label.place(x, (axle - label.height / 2f).roundToInt())
            }
        }
    }
}

/** One tire's figure with the vehicle's verdict under it, spoken as one phrase. */
@Composable
private fun TireLabel(tire: TireUi) {
    val towardVehicle = if (tire.position.isLeft) Alignment.End else Alignment.Start
    Column(
        horizontalAlignment = towardVehicle,
        modifier = Modifier.clearAndSetSemantics { contentDescription = tire.spoken },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Beside the short figure, not the longer words: with a large font only this fits a small screen.
            if (tire.warning) {
                Icon(
                    painter = painterResource(R.drawable.ic_warning),
                    contentDescription = null,
                    tint = Amber,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(3.dp))
            }
            Text(
                text = tire.figure,
                color = if (tire.warning) Amber else Color.White,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
            )
        }
        tire.statusText?.let {
            Text(
                text = it,
                color = Amber,
                textAlign = if (tire.position.isLeft) TextAlign.End else TextAlign.Start,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                lineHeight = 12.sp,
                letterSpacing = 0.sp,
            )
        }
    }
}
