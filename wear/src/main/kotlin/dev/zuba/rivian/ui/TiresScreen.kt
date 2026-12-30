package dev.zuba.rivian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyColumnDefaults
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.R
import dev.zuba.rivian.domain.BodyShape
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.TireUi
import dev.zuba.rivian.domain.TiresUi
import dev.zuba.rivian.domain.VehicleViewState
import kotlin.math.roundToInt

/** The drawing's own coordinates, wheels included. Both shapes share them. */
private const val DRAWING_WIDTH = 100f
private const val DRAWING_HEIGHT = 220f

/** How far down the screen the drawing may reach. Lower, the round edge leaves too little width beside its rear wheels. */
private const val DRAWING_BOTTOM = 0.76f

/** The least height for the drawing: any shorter, and the labels at the front wheels could touch those at the rear. */
private const val DRAWING_LEAST = 0.46f

/** The curved clock at the top of the screen. It grows with the font, so this is a text size. */
private val CLOCK_HEIGHT = 20.sp
private val ROW_GAP = 4.dp

/**
 * The labels grow with the watch's font size only as far as there is room between the wheels and
 * the round edge: up to 1.1x on the smallest screen (192 dp) and 1.3x on a 228 dp one. The
 * figures are title-sized to begin with. The rest of the page grows without a limit.
 */
private const val LARGEST_FONT_SCALE_PER_DP = 1.1f / 192

/** Marks the drawing for the layout tests. It has no semantics otherwise: it is decoration. */
internal const val VEHICLE_DRAWING_TAG = "vehicle-drawing"

private val BodyFill = Color(0xFF34363A)
private val BodyLine = Color(0xFFA9A79F)
private val PanelLine = Color(0xFF6E6F72)
private val Glass = Color(0xFF7F93A3)
private val Roof = Color(0xFF45484D)
private val Bed = Color(0xFF17181A)
private val Lamp = Color(0xFFE8E6DE)
private val Wheel = Color(0xFFD0CEC6)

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
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val typography = MaterialTheme.typography
    val screen = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val clock = with(density) { CLOCK_HEIGHT.toDp() }
    val screenHeight = with(density) { screen.height.toDp() }
    // The drawing takes what the rows above it leave, so the page opens with all of it on screen.
    val drawingHeight = with(density) {
        var above = clock + typography.titleMedium.lineHeight.toDp() + ROW_GAP
        if (state.status.warning) above += typography.bodyMedium.lineHeight.toDp() + ROW_GAP
        (screenHeight * DRAWING_BOTTOM - above).coerceAtLeast(screenHeight * DRAWING_LEAST)
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        val direction = LocalLayoutDirection.current
        ScalingLazyColumn(
            state = listState,
            // Starts right under the clock instead of centering a row, and scrolls far enough
            // for the last row to be clear of the round edge.
            autoCentering = null,
            contentPadding = PaddingValues(
                start = contentPadding.calculateStartPadding(direction),
                top = clock,
                end = contentPadding.calculateEndPadding(direction),
                bottom = screenHeight * (1 - DRAWING_BOTTOM),
            ),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            // The page is one picture. The usual shrinking and fading toward the edges would dim its title.
            scalingParams = ScalingLazyColumnDefaults.scalingParams(edgeScale = 1f, edgeAlpha = 1f),
        ) {
            item(key = "title") { Text(tires?.title ?: "Tires", style = typography.titleMedium) }
            // A warning (stale vehicle data, Home Assistant offline) says how far to trust the figures.
            if (state.status.warning) {
                item(key = "status") { StatusRow(state.status.text, warning = true) }
            }
            if (tires == null) {
                item(key = "none") { Text("Not reported", color = Dim, style = typography.bodyMedium) }
            } else {
                item(key = "tires") { VehicleWithTires(tires, Modifier.height(drawingHeight).fillMaxWidth()) }
            }
            item(key = "last-read") { LastReadRow(state.lastReadText, state.lastReadWarning) }
        }
    }
}

/** The drawing in the middle and each tire's label beside its wheel, level with the axle. */
@Composable
private fun VehicleWithTires(tires: TiresUi, modifier: Modifier) {
    val density = LocalDensity.current
    val largest = LocalWindowInfo.current.containerSize.width / density.density * LARGEST_FONT_SCALE_PER_DP
    val labelDensity = Density(density.density, density.fontScale.coerceAtMost(largest))
    Layout(
        modifier = modifier,
        content = {
            VehicleDrawing(tires)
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

private val TirePosition.isLeft get() = this == TirePosition.FRONT_LEFT || this == TirePosition.REAR_LEFT
private val TirePosition.isFront get() = this == TirePosition.FRONT_LEFT || this == TirePosition.FRONT_RIGHT

/** Where an axle is along the drawing. A pickup's rear one sits further back, under the bed. */
private fun axle(body: BodyShape, position: TirePosition): Float = when {
    position.isFront -> 48f
    body == BodyShape.PICKUP -> 172f
    else -> 168f
}

/**
 * A plain SUV or pickup from above, front at the top: no particular model and nobody's artwork.
 * Drawn rather than bundled so that a wheel can take the warning color.
 */
@Composable
private fun VehicleDrawing(tires: TiresUi) {
    Canvas(Modifier.aspectRatio(DRAWING_WIDTH / DRAWING_HEIGHT, matchHeightConstraintsFirst = true).testTag(VEHICLE_DRAWING_TAG)) {
        scale(size.height / DRAWING_HEIGHT, pivot = Offset.Zero) {
            // Wheels first: the body covers their inner half, as it does from above.
            for (tire in tires.tires) {
                val x = if (tire.position.isLeft) 0f else DRAWING_WIDTH - WHEEL.width
                val y = axle(tires.body, tire.position) - WHEEL.height / 2
                drawRoundRect(if (tire.warning) Amber else Wheel, Offset(x, y), WHEEL, CornerRadius(6f))
            }
            mirrors()
            body()
            when (tires.body) {
                BodyShape.SUV -> suvTop()
                BodyShape.PICKUP -> pickupTop()
            }
        }
    }
}

private val WHEEL = Size(20f, 38f)
private val OUTLINE = Stroke(width = 3f)
private val SEAM = Stroke(width = 2f)

private fun path(build: Path.() -> Unit) = Path().apply(build)

private fun DrawScope.mirrors() {
    drawRoundRect(BodyLine, Offset(3f, 76f), Size(16f, 8f), CornerRadius(4f))
    drawRoundRect(BodyLine, Offset(81f, 76f), Size(16f, 8f), CornerRadius(4f))
}

/** The outline both shapes share: a rounded nose, straight sides and a squarer tail. */
private fun DrawScope.body() {
    val outline = path {
        moveTo(28f, 5f)
        quadraticTo(50f, 1f, 72f, 5f)
        quadraticTo(87f, 8f, 88f, 26f)
        lineTo(88f, 203f)
        quadraticTo(88f, 217f, 74f, 217f)
        lineTo(26f, 217f)
        quadraticTo(12f, 217f, 12f, 203f)
        lineTo(12f, 26f)
        quadraticTo(13f, 8f, 28f, 5f)
        close()
    }
    drawPath(outline, BodyFill)
    drawPath(outline, BodyLine, style = OUTLINE)
    // Headlights.
    drawLine(Lamp, Offset(21f, 13f), Offset(33f, 9f), strokeWidth = 4f, cap = StrokeCap.Round)
    drawLine(Lamp, Offset(79f, 13f), Offset(67f, 9f), strokeWidth = 4f, cap = StrokeCap.Round)
    // The hood's two creases.
    drawLine(PanelLine, Offset(30f, 20f), Offset(26f, 62f), strokeWidth = 2f, cap = StrokeCap.Round)
    drawLine(PanelLine, Offset(70f, 20f), Offset(74f, 62f), strokeWidth = 2f, cap = StrokeCap.Round)
}

/** Wide at the hood and narrower at the roof, as a raked windshield looks from above. */
private fun DrawScope.windshield() = drawPath(
    path {
        moveTo(19f, 74f)
        quadraticTo(50f, 60f, 81f, 74f)
        lineTo(74f, 94f)
        quadraticTo(50f, 87f, 26f, 94f)
        close()
    },
    Glass,
)

/** Side glass from [top] to [bottom], a strip on each side of the roof. */
private fun DrawScope.sideGlass(top: Float, bottom: Float) {
    for (mirrored in listOf(false, true)) {
        fun x(value: Float) = if (mirrored) DRAWING_WIDTH - value else value
        drawPath(
            path {
                moveTo(x(17f), top - 14f)
                lineTo(x(23f), top + 4f)
                lineTo(x(23f), bottom - 4f)
                lineTo(x(17f), bottom + 4f)
                close()
            },
            Glass,
        )
    }
}

private fun DrawScope.roof(top: Float, bottom: Float) {
    drawRoundRect(Roof, Offset(26f, top), Size(48f, bottom - top), CornerRadius(6f))
    drawRoundRect(PanelLine, Offset(26f, top), Size(48f, bottom - top), CornerRadius(6f), style = SEAM)
}

/** The roof runs almost to the tail and ends in a rear window. */
private fun DrawScope.suvTop() {
    windshield()
    sideGlass(94f, 188f)
    roof(97f, 189f)
    drawPath(
        path {
            moveTo(27f, 193f)
            lineTo(73f, 193f)
            lineTo(79f, 207f)
            quadraticTo(50f, 211f, 21f, 207f)
            close()
        },
        Glass,
    )
}

/** A short cab, then an open bed with its floor ribs and the tailgate's seam. */
private fun DrawScope.pickupTop() {
    windshield()
    sideGlass(94f, 132f)
    roof(97f, 130f)
    drawRoundRect(Glass, Offset(26f, 134f), Size(48f, 6f), CornerRadius(2f))
    drawRoundRect(Bed, Offset(20f, 147f), Size(60f, 58f), CornerRadius(4f))
    drawRoundRect(BodyLine, Offset(20f, 147f), Size(60f, 58f), CornerRadius(4f), style = SEAM)
    for (x in listOf(32f, 44f, 56f, 68f)) drawLine(PanelLine, Offset(x, 153f), Offset(x, 199f), strokeWidth = 2f)
    drawLine(PanelLine, Offset(18f, 211f), Offset(82f, 211f), strokeWidth = 2f)
}
