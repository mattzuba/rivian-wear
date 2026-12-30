package dev.zuba.rivian.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.domain.BodyShape
import dev.zuba.rivian.domain.DoorsUi
import dev.zuba.rivian.domain.Opening
import dev.zuba.rivian.domain.OpeningUi
import dev.zuba.rivian.domain.VehicleViewState
import kotlin.math.roundToInt

/** How far down the screen the drawing and its labels may reach. Lower, the round edge would cut the rear's label. */
private const val PICTURE_BOTTOM = 0.86f

/** The least height for them: any shorter, and the vehicle is too small to make out. */
private const val PICTURE_LEAST = 0.6f

/** How far an open door reaches out beyond the drawing's side, and an open liftgate or tailgate beyond its tail. */
private const val DOOR_REACH = 30f
private const val REAR_REACH = 20f

/**
 * The vehicle from above with each door, the frunk and the rear drawn open or closed and named so
 * beside it, read-only. Like Connectivity it draws the shared view state, starts no read of its own
 * and can send nothing. What is open has the accent color, never the amber of a warning.
 */
@Composable
fun DoorsScreen(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DoorsContent(state)
}

@Composable
internal fun DoorsContent(state: VehicleViewState) {
    // Down to the end of the screen, so that the page does not open with half of the next row in view.
    val below = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * (1 - PICTURE_BOTTOM)
    OverheadPage(
        state = state,
        title = "Doors",
        pictureBottom = PICTURE_BOTTOM,
        pictureLeast = PICTURE_LEAST,
        picture = state.doors?.let { { height -> VehicleWithDoors(it, Modifier.padding(bottom = below).height(height).fillMaxWidth()) } },
    )
}

/** The drawing in the middle, a label beside each door, the frunk's before the nose and the rear's behind the tail. */
@Composable
private fun VehicleWithDoors(doors: DoorsUi, modifier: Modifier) {
    val labelDensity = overheadLabelDensity()
    val frame = Frame(doors)
    Layout(
        modifier = modifier,
        content = {
            VehicleWithOpenings(doors, frame)
            CompositionLocalProvider(LocalDensity provides labelDensity) { doors.openings.forEach { OpeningLabel(it) } }
        },
    ) { measurables, constraints ->
        val gap = 3.dp.roundToPx()
        val labels = doors.openings.map { it.opening }.zip(measurables.drop(1).map { it.measure(Constraints()) }).toMap()
        val top = labels.getValue(Opening.FRUNK).height
        // Leaves room for an open rear and a label as tall as the frunk's whatever the rear is doing,
        // so the vehicle is always the same size.
        val scale = (constraints.maxHeight - top * 2) / (DRAWING_HEIGHT + REAR_REACH)
        val drawing = measurables.first().measure(Constraints.fixed((frame.width * scale).roundToInt(), (frame.height * scale).roundToInt()))
        // The vehicle stays in the middle, whichever side has a door open.
        val left = (constraints.maxWidth / 2f - (frame.left + DRAWING_WIDTH / 2) * scale).roundToInt()
        // Each door's label beside its door. A large font on a small screen needs more than the
        // distance between two doors, and then moves the front one up and the rear one down.
        val apart = (labelLine(doors.body, front = false) - labelLine(doors.body, front = true)) * scale
        val push = ((labels.getValue(Opening.FRONT_LEFT_DOOR).height + 1.dp.roundToPx() - apart) / 2).coerceAtLeast(0f)
        layout(constraints.maxWidth, constraints.maxHeight) {
            drawing.place(left, top)
            for ((opening, label) in labels) when (opening) {
                Opening.FRUNK -> label.place((constraints.maxWidth - label.width) / 2, 0)
                Opening.REAR -> label.place((constraints.maxWidth - label.width) / 2, top + drawing.height)
                else -> {
                    val line = labelLine(doors.body, opening.isFrontDoor) * scale + if (opening.isFrontDoor) -push else push
                    val y = top + line - label.height / 2f
                    // The vehicle's left is the screen's left, whichever way the language reads.
                    label.place(if (opening.isLeft) left - gap - label.width else left + drawing.width + gap, y.roundToInt())
                }
            }
        }
    }
}

/** What one opening is doing, spoken with its name. */
@Composable
private fun OpeningLabel(opening: OpeningUi) {
    Row(modifier = Modifier.clearAndSetSemantics { contentDescription = opening.spoken }) {
        opening.caption?.let {
            Text(it, color = Dim, fontSize = 12.sp, lineHeight = LABEL_LINE, maxLines = 1, modifier = Modifier.alignByBaseline())
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = opening.text,
            color = when {
                opening.open -> MaterialTheme.colorScheme.primary
                opening.reported -> Color.White
                else -> Dim
            },
            fontSize = if (opening.caption == null) 14.sp else 13.sp,
            lineHeight = LABEL_LINE,
            fontWeight = if (opening.open) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

private val LABEL_LINE = 15.sp

private val Opening.isLeft get() = this == Opening.FRONT_LEFT_DOOR || this == Opening.REAR_LEFT_DOOR
private val Opening.isFrontDoor get() = this == Opening.FRONT_LEFT_DOOR || this == Opening.FRONT_RIGHT_DOOR
private val Opening.isDoor get() = this != Opening.FRUNK && this != Opening.REAR

/** The part of the plane the drawing takes, in its own coordinates: the vehicle, and whatever sticks out of it. */
private class Frame(doors: DoorsUi) {
    val left = if (doors.openings.any { it.open && it.opening.isDoor && it.opening.isLeft }) DOOR_REACH else 0f
    private val right = if (doors.openings.any { it.open && it.opening.isDoor && !it.opening.isLeft }) DOOR_REACH else 0f
    val width = left + DRAWING_WIDTH + right
    val height = DRAWING_HEIGHT + if (doors.openings.any { it.open && it.opening == Opening.REAR }) REAR_REACH else 0f
}

/** From where to where along the drawing a door is. It is hinged at the first. */
private fun door(body: BodyShape, opening: Opening): ClosedFloatingPointRange<Float> = when (body) {
    BodyShape.SUV -> if (opening.isFrontDoor) 77f..115f else 118f..150f
    BodyShape.PICKUP -> if (opening.isFrontDoor) 77f..108f else 111f..141f
}

/** Where a door's label is centered along the drawing. Within the door, a little toward its own end of the vehicle. */
private fun labelLine(body: BodyShape, front: Boolean): Float = when {
    front -> 88f
    body == BodyShape.PICKUP -> 133f
    else -> 138f
}

@Composable
private fun VehicleWithOpenings(doors: DoorsUi, frame: Frame) {
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    Canvas(Modifier.testTag(VEHICLE_DRAWING_TAG)) {
        withTransform({
            scale(size.height / frame.height, size.height / frame.height, pivot = Offset.Zero)
            translate(left = frame.left)
        }) {
            wheels(doors.body) { Wheel }
            for (it in doors.openings) if (it.opening.isFrontDoor && !it.open) mirror(it.opening.isLeft)
            vehicle(doors.body)
            for (it in doors.openings) when (it.opening) {
                Opening.FRUNK -> frunk(it, accent)
                Opening.REAR -> if (doors.body == BodyShape.PICKUP) tailgate(it, accent, onAccent) else liftgate(it, accent)
                else -> sideDoor(it, door(doors.body, it.opening), accent)
            }
        }
    }
}

private val EDGE = Stroke(width = 2.5f)

/** The outline of something closed: like the body's own when it was reported so, dimmed when nothing was reported. */
private val OpeningUi.closedLine get() = if (reported) BodyLine else NotReportedLine
private val NotReportedLine = Color(0xFF55565A)

/** A panel along the vehicle's side. Open, it has swung out around its front edge and left a dark gap. */
private fun DrawScope.sideDoor(door: OpeningUi, along: ClosedFloatingPointRange<Float>, accent: Color) {
    val length = along.endInclusive - along.start
    // Drawn for the left side. The right one is its mirror image.
    withTransform({ if (!door.opening.isLeft) scale(-1f, 1f, pivot = Offset(DRAWING_WIDTH / 2, 0f)) }) {
        drawRect(Color.Black, Offset(9f, along.start), Size(10f, length))
        if (door.open) {
            rotate(DOOR_ANGLE, pivot = Offset(13f, along.start + 1)) {
                if (door.opening.isFrontDoor) mirror(left = true)
                drawRoundRect(accent, Offset(8f, along.start), Size(10f, length), CornerRadius(3f))
            }
        } else {
            drawRoundRect(BodyFill, Offset(11f, along.start), Size(7f, length), CornerRadius(2f))
            drawRoundRect(door.closedLine, Offset(11f, along.start), Size(7f, length), CornerRadius(2f), style = EDGE)
        }
    }
}

private const val DOOR_ANGLE = 66f

private fun quad(topWidth: Float, top: Float, bottomWidth: Float, bottom: Float) = Path().apply {
    moveTo(DRAWING_WIDTH / 2 - topWidth / 2, top)
    lineTo(DRAWING_WIDTH / 2 + topWidth / 2, top)
    lineTo(DRAWING_WIDTH / 2 + bottomWidth / 2, bottom)
    lineTo(DRAWING_WIDTH / 2 - bottomWidth / 2, bottom)
    close()
}

/** The hood. Open, it stands up in front of the windshield, so that little of it shows from above, and the trunk under it is bare. */
private fun DrawScope.frunk(frunk: OpeningUi, accent: Color) {
    if (frunk.open) {
        drawPath(quad(54f, 17f, 60f, 52f), Color.Black)
        drawPath(quad(54f, 17f, 60f, 52f), accent, style = EDGE)
        drawPath(quad(66f, 50f, 72f, 63f), accent)
    } else {
        drawPath(quad(50f, 18f, 60f, 62f), frunk.closedLine, style = EDGE)
    }
}

/** An SUV's rear. Open, it stands out behind the tail with its window in it. */
private fun DrawScope.liftgate(rear: OpeningUi, accent: Color) {
    if (rear.open) {
        drawPath(quad(52f, 192f, 72f, 238f), accent)
        drawPath(quad(46f, 203f, 56f, 224f), Glass)
    } else {
        drawPath(quad(50f, 191f, 66f, 211f), rear.closedLine, style = EDGE)
    }
}

/** A pickup's rear. Open, it lies flat behind the bed and carries on its floor. */
private fun DrawScope.tailgate(rear: OpeningUi, accent: Color, onAccent: Color) {
    if (rear.open) {
        drawRect(Bed, Offset(21f, 200f), Size(58f, 12f))
        drawRoundRect(accent, Offset(16f, 209f), Size(68f, 29f), CornerRadius(4f))
        for (x in listOf(32f, 44f, 56f, 68f)) drawLine(onAccent, Offset(x, 215f), Offset(x, 232f), strokeWidth = 2f, cap = StrokeCap.Round)
    } else {
        drawRoundRect(rear.closedLine, Offset(18f, 207f), Size(64f, 8f), CornerRadius(2f), style = EDGE)
    }
}
