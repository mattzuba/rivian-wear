package dev.zuba.rivian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyColumnDefaults
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.domain.BodyShape
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.VehicleViewState

/** The drawing's own coordinates, wheels included. Both shapes share them. */
internal const val DRAWING_WIDTH = 100f
internal const val DRAWING_HEIGHT = 220f

/** The curved clock at the top of the screen. It grows with the font, so this is a text size. */
private val CLOCK_HEIGHT = 20.sp
private val ROW_GAP = 4.dp

/** How much of the screen can be scrolled free below the last row, so that it clears the round edge. */
private const val ROOM_BELOW = 0.24f

/**
 * The labels beside the vehicle grow with the watch's font size only as far as there is room
 * before the round edge: up to 1.1x on the smallest screen (192 dp) and 1.3x on a 228 dp one.
 * The rest of the page grows without a limit.
 */
private const val LARGEST_FONT_SCALE_PER_DP = 1.1f / 192

/** Marks the drawing for the layout tests. It has no semantics otherwise: it is decoration. */
internal const val VEHICLE_DRAWING_TAG = "vehicle-drawing"

internal val BodyFill = Color(0xFF34363A)
internal val BodyLine = Color(0xFFA9A79F)
internal val PanelLine = Color(0xFF6E6F72)
internal val Glass = Color(0xFF7F93A3)
private val Roof = Color(0xFF45484D)
internal val Bed = Color(0xFF17181A)
private val Lamp = Color(0xFFE8E6DE)
internal val Wheel = Color(0xFFD0CEC6)

/**
 * A page that is one picture of the vehicle from above: the title, a warning about the data if
 * there is one, the [picture], then when Home Assistant was last read. Read-only: it starts no
 * read and can send nothing.
 *
 * @param pictureBottom how far down the screen the picture may reach, as a share of its height
 * @param pictureLeast the least height for the picture, likewise. The page scrolls when that is too tall.
 * @param picture draws itself at the height it is given. Null when the vehicle reported nothing to draw.
 */
@Composable
internal fun OverheadPage(
    state: VehicleViewState,
    title: String,
    pictureBottom: Float,
    pictureLeast: Float,
    picture: (@Composable (Dp) -> Unit)?,
) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val typography = MaterialTheme.typography
    val screen = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val clock = with(density) { CLOCK_HEIGHT.toDp() }
    val screenHeight = with(density) { screen.height.toDp() }
    // The picture takes what the rows above it leave, so the page opens with all of it on screen.
    val pictureHeight = with(density) {
        var above = clock + typography.titleMedium.lineHeight.toDp() + ROW_GAP
        if (state.status.warning) above += typography.bodyMedium.lineHeight.toDp() * state.status.parts.size + ROW_GAP
        (screenHeight * pictureBottom - above).coerceAtLeast(screenHeight * pictureLeast)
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
                bottom = screenHeight * ROOM_BELOW,
            ),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            // The page is one picture. The usual shrinking and fading toward the edges would dim its title.
            scalingParams = ScalingLazyColumnDefaults.scalingParams(edgeScale = 1f, edgeAlpha = 1f),
        ) {
            item(key = "title") { Text(title, style = typography.titleMedium) }
            // A warning (stale vehicle data, Home Assistant offline) says how far to trust the picture.
            if (state.status.warning) {
                item(key = "status") { StatusRow(state.status) }
            }
            if (picture == null) {
                item(key = "none") { Text("Not reported", color = Dim, style = typography.bodyMedium) }
            } else {
                item(key = "picture") { picture(pictureHeight) }
            }
            item(key = "last-read") { LastReadRow(state.lastReadText, state.lastReadWarning) }
        }
    }
}

/** What the labels beside the vehicle are measured with. See [LARGEST_FONT_SCALE_PER_DP]. */
@Composable
internal fun overheadLabelDensity(): Density {
    val density = LocalDensity.current
    val largest = LocalWindowInfo.current.containerSize.width / density.density * LARGEST_FONT_SCALE_PER_DP
    return Density(density.density, density.fontScale.coerceAtMost(largest))
}

/** The vehicle's left is the screen's left, whichever way the language reads. */
internal val TirePosition.isLeft get() = this == TirePosition.FRONT_LEFT || this == TirePosition.REAR_LEFT
private val TirePosition.isFront get() = this == TirePosition.FRONT_LEFT || this == TirePosition.FRONT_RIGHT

/** Where an axle is along the drawing. A pickup's rear one sits further back, under the bed. */
internal fun axle(body: BodyShape, position: TirePosition): Float = when {
    position.isFront -> 48f
    body == BodyShape.PICKUP -> 172f
    else -> 168f
}

/** The vehicle and nothing around it, each wheel in the color [wheel] gives it. */
@Composable
internal fun VehicleDrawing(body: BodyShape, wheel: (TirePosition) -> Color) {
    Canvas(Modifier.aspectRatio(DRAWING_WIDTH / DRAWING_HEIGHT, matchHeightConstraintsFirst = true).testTag(VEHICLE_DRAWING_TAG)) {
        scale(size.height / DRAWING_HEIGHT, pivot = Offset.Zero) {
            wheels(body, wheel)
            mirror(left = true)
            mirror(left = false)
            vehicle(body)
        }
    }
}

private val WHEEL = Size(20f, 38f)
private val OUTLINE = Stroke(width = 3f)
private val SEAM = Stroke(width = 2f)

private fun path(build: Path.() -> Unit) = Path().apply(build)

/** Drawn before [vehicle]: the body covers a wheel's inner half, as it does from above. */
internal fun DrawScope.wheels(body: BodyShape, color: (TirePosition) -> Color) {
    for (position in TirePosition.entries) {
        val x = if (position.isLeft) 0f else DRAWING_WIDTH - WHEEL.width
        drawRoundRect(color(position), Offset(x, axle(body, position) - WHEEL.height / 2), WHEEL, CornerRadius(6f))
    }
}

/** Drawn before [vehicle], which covers its inner end. On its own because it goes with an open front door. */
internal fun DrawScope.mirror(left: Boolean) =
    drawRoundRect(BodyLine, Offset(if (left) 3f else 81f, 76f), Size(16f, 8f), CornerRadius(4f))

/**
 * A plain SUV or pickup from above, front at the top: no particular model and nobody's artwork.
 * Drawn rather than bundled so that a part of it can change its color or its shape.
 */
internal fun DrawScope.vehicle(shape: BodyShape) {
    body()
    when (shape) {
        BodyShape.SUV -> suvTop()
        BodyShape.PICKUP -> pickupTop()
    }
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
