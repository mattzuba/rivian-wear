package dev.zuba.rivian.tile

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.OptIn
import androidx.wear.protolayout.ColorBuilders.ColorProp
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.DimensionBuilders.DegreesProp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcText
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.expression.ProtoLayoutExperimental
import androidx.wear.protolayout.layout.box
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.padding
import dev.zuba.rivian.domain.wholeCuts
import kotlin.math.acos

private const val NAME_SP = 12f
private const val NAME_WEIGHT = 500

/** Between the ring's inner edge and the lowest a letter such as "g" can reach. */
internal const val RING_CLEARANCE_DP = 3f

/** What the name keeps between itself and everything else on the tile. */
internal const val NAME_CLEARANCE_DP = 4f

/** How far a tall letter ("d", "l") rises above the line, as a share of the text size. */
private const val LETTER_HEIGHT = 0.76f

/**
 * The name is measured here but drawn by the watch's tile renderer, in another process and
 * possibly in another version of the system font. This share of the room is left unused so
 * that slightly wider letters over there still fit.
 */
private const val FONT_MARGIN = 0.05f

/**
 * The vehicle's name along the bottom, just inside the ring, on ground nothing else uses. It is
 * not clickable. Null if not even a shortened name has room.
 */
// Only for the name of the medium weight, which the library still marks experimental.
@OptIn(markerClass = [ProtoLayoutExperimental::class])
internal fun MaterialScope.curvedName(name: String): LayoutElement? {
    val text = fittedName(name, deviceConfiguration) ?: return null
    val style = LayoutElementBuilders.FontStyle.Builder()
        .setSize(DimensionBuilders.sp(NAME_SP))
        .setWeight(LayoutElementBuilders.FONT_WEIGHT_MEDIUM)
        .setColor(ColorProp.Builder(TileColors.SECONDARY.toInt()).build())
        .build()
    // Drawn counterclockwise so that the letters stand upright at the bottom of the circle.
    // Centered on 180 degrees, so the arc lands in the same place even on renderers before
    // 1.520, which can get an arc's own direction wrong.
    val arc = Arc.Builder()
        .setAnchorAngle(DegreesProp.Builder(180f).build())
        .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
        .setArcDirection(LayoutElementBuilders.ARC_DIRECTION_COUNTER_CLOCKWISE)
        .addContent(
            ArcText.Builder()
                .setText(text)
                .setFontStyle(style)
                .setArcDirection(LayoutElementBuilders.ARC_DIRECTION_COUNTER_CLOCKWISE)
                .build()
        )
        .build()
    return box(
        arc,
        width = expand(),
        height = expand(),
        modifier = LayoutModifier.padding(RING_INSET_DP + RING_THICKNESS_DP + RING_CLEARANCE_DP),
    )
}

/**
 * [name], shortened if it is too long for this screen and font size. Curved text has no
 * ellipsis of its own. The limit depends on nothing the tile is showing, so the name reads the
 * same in every state.
 */
internal fun fittedName(name: String, device: DeviceParameters): String? {
    // In dp throughout: at this text size Android scales sp in proportion.
    val textSize = NAME_SP * device.fontScale
    val paint = Paint().apply {
        // Measured large and scaled back, so that rounding to whole pixels does not count.
        this.textSize = textSize * MEASURE_SCALE
        typeface = nameTypeface()
    }
    val baseline = device.screenWidthDp / 2f - RING_INSET_DP - RING_THICKNESS_DP - RING_CLEARANCE_DP -
        paint.fontMetrics.descent / MEASURE_SCALE
    val letterTops = baseline - LETTER_HEIGHT * textSize

    // The name rises toward its ends. It must stop before its letters come level with the time,
    // the lowest thing above it, which can be as wide as the name when it carries a date.
    val cosine = (timeBottom(device) + NAME_CLEARANCE_DP) / letterTops
    if (letterTops <= 0f || cosine >= 1f) return null
    val room = 2 * acos(cosine) * baseline * (1 - FONT_MARGIN)
    return shortened(name, room) { paint.measureText(it) / MEASURE_SCALE }
}

private const val MEASURE_SCALE = 10f

/**
 * How far below the middle of the screen the time at the bottom of the content reaches, in dp,
 * in the state where it is lowest: under two status lines. The steps are the ones the layout
 * takes for a large screen and a large font. Measured from renders; `TileRenderTest` holds the
 * clearance that results, so it fails if the layout changes and these no longer do.
 */
private fun timeBottom(device: DeviceParameters): Float {
    fun above(scale: Float) = (device.fontScale - scale).coerceAtLeast(0f)
    return when {
        device.hasLargeFont -> 54f + 28f * above(1.3f)
        device.isLargeScreen -> 60.5f + 10f * above(1f)
        else -> 55f + 25f * above(1f)
    }
}

/** The font the tile renderer uses for this weight: the system's own since Android 16, Roboto before. */
private fun nameTypeface(): Typeface {
    val family = if (Build.VERSION.SDK_INT >= 36) "font-family-system-surfaces-device-default" else "sans-serif"
    // A family the watch does not have gives its default font.
    return Typeface.create(Typeface.create(family, Typeface.NORMAL), NAME_WEIGHT, false)
}

/**
 * As much of the start of [name] as fits in [room] with "…" after it, or all of it if it fits.
 * Never splits a character and never leaves a space before the "…". Null if nothing fits.
 */
internal fun shortened(name: String, room: Float, width: (String) -> Float): String? {
    if (width(name) <= room) return name
    return name.wholeCuts().map { name.take(it).trimEnd() + "…" }.lastOrNull { it.length > 1 && width(it) <= room }
}
