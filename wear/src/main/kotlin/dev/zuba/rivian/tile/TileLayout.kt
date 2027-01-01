package dev.zuba.rivian.tile

import android.content.ComponentName
import androidx.annotation.DrawableRes
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.ColorProp
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.DimensionBuilders.DegreesProp
import androidx.wear.protolayout.DimensionBuilders.DpProp
import androidx.wear.protolayout.DimensionBuilders.WrappedDimensionProp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcLine
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.expression.AnimationParameterBuilders.AnimationParameters
import androidx.wear.protolayout.expression.AnimationParameterBuilders.AnimationSpec
import androidx.wear.protolayout.expression.AnimationParameterBuilders.Repeatable
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicColor
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.box
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.layout.row
import androidx.wear.protolayout.layout.spacer
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.background
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.clip
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.modifiers.padding
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import dev.zuba.rivian.NavHint
import dev.zuba.rivian.R
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.ControlIcon
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.ControlUi
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ringMark
import dev.zuba.rivian.domain.ringSweepDegrees
import dev.zuba.rivian.domain.ringTip

/**
 * Black background and white text. The one accent is the user's choice and arrives as an
 * [Accent]; warnings are always amber, so they read as warnings beside any accent.
 */
internal object TileColors {
    const val WARNING = 0xFFFFB300L
    const val BLACK = 0xFF000000L
    const val WHITE = 0xFFFFFFFFL
    const val SECONDARY = 0xFFD0CEC6L
    const val DIM = 0xFF8A8983L
    const val TRACK = 0xFF3A3A38L
    const val BUTTON = 0xFF2E2E2CL
    const val BUTTON_INACTIVE = 0xFF1A1A19L
}

private val Float.dp: DpProp get() = DimensionBuilders.dp(this)

internal val Accent.color get() = argb.argb
internal val Accent.onColor get() = onArgb.argb

internal const val RING_THICKNESS_DP = 5f
internal const val RING_INSET_DP = 2f
internal const val TAP_TARGET_DP = 48f

/** How long the pulsing tip takes to fade one way. In and out again takes twice this. */
internal const val RING_TIP_FADE_MILLIS = 750L

internal val DeviceParameters.isLargeScreen: Boolean get() = screenWidthDp >= 225
internal val DeviceParameters.hasLargeFont: Boolean get() = fontScale > 1.1f

@DrawableRes
internal fun ControlIcon.drawable(): Int = when (this) {
    ControlIcon.CLIMATE_OFF -> R.drawable.ic_climate_off
    ControlIcon.CLIMATE_ON -> R.drawable.ic_climate_on
    ControlIcon.LOCK_CLOSED -> R.drawable.ic_lock
    ControlIcon.LOCK_OPEN -> R.drawable.ic_lock_open
    ControlIcon.LOCK_UNKNOWN -> R.drawable.ic_lock_unknown
    ControlIcon.LIFTGATE_CLOSED -> R.drawable.ic_liftgate_closed
    ControlIcon.LIFTGATE_OPEN -> R.drawable.ic_liftgate_open
    ControlIcon.TAILGATE_CLOSED -> R.drawable.ic_tailgate_closed
    ControlIcon.TAILGATE_OPEN -> R.drawable.ic_tailgate_open
    ControlIcon.FRUNK_CLOSED -> R.drawable.ic_frunk_closed
    ControlIcon.FRUNK_OPEN -> R.drawable.ic_frunk_open
    ControlIcon.STEERING_HEAT_OFF -> R.drawable.ic_wheel_heat_off
    ControlIcon.STEERING_HEAT_ON -> R.drawable.ic_wheel_heat_on
    ControlIcon.SEAT_HEAT_OFF -> R.drawable.ic_seat_heat_off
    ControlIcon.SEAT_HEAT_ON -> R.drawable.ic_seat_heat_on
    ControlIcon.ALARM_OFF -> R.drawable.ic_alarm_off
    ControlIcon.ALARM_ON -> R.drawable.ic_alarm_on
}

/**
 * Draws one [VehicleViewState]. This file contains no decisions: what each button does was
 * settled by the domain layer, and the IDs it may fire were issued by [TileController].
 *
 * @param actionIds one-use click IDs for single-tap controls
 * @param refreshId one-use click ID for the footer refresh, or null to leave the footer inert
 * @param activity the app's only exported activity, opened with a navigation hint
 * @param accent the color of the ring, of a running control and of the setup button
 * @param name the vehicle's name to draw along the bottom, or null for none, from [tileName]
 */
fun MaterialScope.rivianTileLayout(
    state: VehicleViewState,
    actionIds: Map<ControlId, String>,
    refreshId: String?,
    activity: ComponentName,
    accent: Accent,
    name: String?,
): LayoutElement {
    val content =
        if (state.needsSetup) setupContent(state, activity, accent)
        else vehicleContent(state, actionIds, refreshId, activity, accent)
    // The name comes before the content, so nothing in it can cover a tap target.
    val layers = listOfNotNull(batteryRing(state, accent), name?.let { curvedName(it) }, content)
    return box(
        *layers.toTypedArray(),
        width = expand(),
        height = expand(),
        horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER,
    )
}

/**
 * A full-circle track with the charge drawn over it. Built from plain arcs rather than the
 * Material progress indicator, which always leaves a gap between its ends: here 100% closes
 * the circle with no seam, 0% shows only the track, and unknown shows only the track too
 * (the headline says "—", so unknown is never mistaken for empty).
 *
 * While charging, a short tip past the end of the charge fades in and out. A white tick marks the
 * charge limit, with a black gap on each side so that it stands out on a light accent and on the
 * track alike.
 */
private fun batteryRing(state: VehicleViewState, accent: Accent): LayoutElement {
    fun arc(sweepDegrees: Float, color: ColorProp, startDegrees: Float = 0f): Arc =
        Arc.Builder()
            .setAnchorAngle(DegreesProp.Builder(startDegrees).build())
            .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
            .addContent(
                ArcLine.Builder()
                    .setLength(DegreesProp.Builder(sweepDegrees).build())
                    .setThickness(DpProp.Builder(RING_THICKNESS_DP).build())
                    .setColor(color)
                    // Butt ends keep 50% at exactly the right half and let 100% meet itself cleanly.
                    .setStrokeCap(LayoutElementBuilders.STROKE_CAP_BUTT)
                    .build()
            )
            .build()

    fun solid(color: Long): ColorProp = ColorProp.Builder(color.toInt()).build()

    val sweep = ringSweepDegrees(state.ringFraction)
    val tip = if (state.ringCharging) ringTip(state.ringFraction) else null
    val mark = ringMark(state.ringLimitFraction)
    val layers = buildList {
        add(arc(360f, solid(TileColors.TRACK)))
        // Under the charge, so the end of the charge is drawn the same with a tip as without.
        if (tip != null) add(arc(tip.sweepDegrees, tipColor(accent), tip.startDegrees))
        if (sweep != null && sweep > 0f) add(arc(sweep, solid(accent.argb)))
        // Last, so the charge and the pulsing tip pass under it and it always looks the same.
        if (mark != null) {
            add(arc(mark.gapSweepDegrees, solid(TileColors.BLACK), mark.gapStartDegrees))
            add(arc(mark.sweepDegrees, solid(TileColors.WHITE), mark.startDegrees))
        }
    }
    return box(
        *layers.toTypedArray(),
        width = expand(),
        height = expand(),
        modifier = LayoutModifier.padding(RING_INSET_DP),
    )
}

/**
 * Fades between the accent and the track, without end. Where nothing animates the tip has to
 * rest in the track color, or the ring would show more charge than there is. A renderer with no
 * animation to spare, or too old for one, shows the plain color given here. With animations
 * turned off on the watch an animation jumps to its end instead, even one that repeats without
 * end, so the track must also be the color the fade ends on, not the one it starts from.
 */
private fun tipColor(accent: Accent): ColorProp =
    ColorProp.Builder(TileColors.TRACK.toInt())
        .setDynamicValue(
            DynamicColor.animate(
                accent.argb.toInt(),
                TileColors.TRACK.toInt(),
                AnimationSpec.Builder()
                    .setAnimationParameters(AnimationParameters.Builder().setDurationMillis(RING_TIP_FADE_MILLIS).build())
                    .setRepeatable(Repeatable.INFINITE_REPEATABLE_WITH_REVERSE)
                    .build(),
            )
        )
        .build()

private fun MaterialScope.vehicleContent(
    state: VehicleViewState,
    actionIds: Map<ControlId, String>,
    refreshId: String?,
    activity: ComponentName,
    accent: Accent,
): LayoutElement {
    val largeScreen = deviceConfiguration.isLargeScreen
    val largeFont = deviceConfiguration.hasLargeFont
    val openDetails = clickable(action = launch(activity, NavHint.DEST_DETAILS), id = "details")

    // The headline is the largest type on the tile. With large system fonts, step the style
    // down rather than truncate a number.
    val headlineStyle = when {
        largeFont && deviceConfiguration.screenWidthDp < 200 -> Typography.TITLE_SMALL
        largeFont -> Typography.TITLE_MEDIUM
        largeScreen -> Typography.DISPLAY_SMALL
        else -> Typography.TITLE_LARGE
    }
    val headline = text(
        text = state.headline.layoutString,
        typography = headlineStyle,
        color = TileColors.WHITE.argb,
        maxLines = 1,
        modifier = LayoutModifier.contentDescription(state.contentDescription),
    )

    val statusColor = (if (state.status.warning) TileColors.WARNING else TileColors.SECONDARY).argb
    val statusStyle = if (largeFont) Typography.BODY_EXTRA_SMALL else Typography.BODY_SMALL
    fun statusText(value: String) = text(text = value.layoutString, typography = statusStyle, color = statusColor, maxLines = 1)

    // A two-part message ("Not confirmed • Check status") is too wide for one line on a round
    // screen, so each part gets its own line. Kept inside a fixed width so that a long reason
    // is shortened with an ellipsis rather than running into the ring.
    val parts = state.status.parts
    val twoLines = parts.size == 2
    // On the smallest screens the header's tap target is as wide as this, and higher up with two
    // lines, so a little less keeps its corners on the round screen. Large fonts need the width.
    val secondLineWidth = deviceConfiguration.screenWidthDp * (if (deviceConfiguration.screenWidthDp < 200 && !largeFont) 0.59f else 0.62f)
    val firstLine: LayoutElement =
        if (state.status.warning) {
            // A warning is marked with an icon as well as color.
            row(
                tileIcon(R.drawable.ic_warning, 14f, TileColors.WARNING),
                spacer(width = 4f.dp),
                statusText(parts[0]),
                verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER,
            )
        } else statusText(parts[0])
    val status: LayoutElement =
        if (twoLines) {
            column(
                firstLine,
                box(
                    statusText(parts[1]),
                    width = secondLineWidth.dp,
                    horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
                ),
                horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
            )
        } else firstLine

    // Tapping the readings opens Details. The tap target is never smaller than 48 dp, even
    // where the two lines of text are shorter than that.
    val minTarget = WrappedDimensionProp.Builder().setMinimumSize(DpProp.Builder(TAP_TARGET_DP).build()).build()
    val headerBlock = box(
        column(
            headline,
            spacer(height = (if (largeFont) 0f else 2f).dp),
            status,
            horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        ),
        width = minTarget,
        height = minTarget,
        // With two lines the second line's box is already wider than most texts, and padding would push the corners off the screen.
        modifier = LayoutModifier.clickable(openDetails).padding(horizontal = if (twoLines) 0f else 8f, vertical = 0f),
        horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER,
    )

    val buttons = state.tileControls.flatMapIndexed { index, control ->
        listOfNotNull(
            if (index > 0) spacer(width = (if (largeScreen) 14f else 10f).dp) else null,
            controlButton(control, actionIds[control.id], activity, accent),
        )
    }
    val controlsRow: LayoutElement? =
        if (buttons.isEmpty()) null
        else row(*buttons.toTypedArray(), verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER)

    val footer = footer(state, refreshId)

    val children = buildList {
        add(headerBlock)
        // With large fonts every dp goes to the text.
        if (!largeFont) add(spacer(height = (if (largeScreen) 8f else 4f).dp))
        if (controlsRow != null) add(controlsRow)
        add(footer)
    }
    return column(*children.toTypedArray(), horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
}

/** One fixed-position, 48 dp control. The icon is the observed state; the action is in the spoken label. */
private fun MaterialScope.controlButton(control: ControlUi, actionId: String?, activity: ComponentName, accent: Accent): LayoutElement {
    val press = control.press
    val onClick: Clickable = when {
        // In progress: taps never send. They open the details screen, which only reads.
        control.busy -> clickable(action = launch(activity, NavHint.DEST_DETAILS), id = "busy-${control.id.name}")
        press is Press.OneTap && actionId != null -> clickable(action = loadAction(), id = actionId)
        press is Press.Confirm ->
            clickable(action = launch(activity, NavHint.DEST_CONFIRM, control.id), id = "confirm-${control.id.name}")
        else -> clickable(action = launch(activity, NavHint.DEST_DETAILS), id = "status-${control.id.name}")
    }
    val actionable = !control.busy && press !is Press.None
    val colors = when {
        control.busy -> ButtonColors(containerColor = TileColors.BUTTON_INACTIVE.argb, iconColor = accent.color)
        control.active -> ButtonColors(containerColor = accent.color, iconColor = accent.onColor)
        actionable -> ButtonColors(containerColor = TileColors.BUTTON.argb, iconColor = TileColors.WHITE.argb)
        else -> ButtonColors(containerColor = TileColors.BUTTON_INACTIVE.argb, iconColor = TileColors.DIM.argb)
    }
    return iconButton(
        onClick = onClick,
        iconContent = { icon(resource = imageResource(androidImage = androidImageResource(control.icon.drawable()))) },
        modifier = LayoutModifier.contentDescription(control.contentDescription),
        width = TAP_TARGET_DP.dp,
        height = TAP_TARGET_DP.dp,
        colors = colors,
    )
}

/** Refresh icon plus the time of the last successful read. Tapping it performs one read. */
private fun MaterialScope.footer(state: VehicleViewState, refreshId: String?): LayoutElement {
    val color = if (state.lastReadWarning) TileColors.WARNING else TileColors.DIM
    val content = row(
        tileIcon(R.drawable.ic_refresh, 14f, color),
        spacer(width = 4f.dp),
        text(
            text = state.lastReadText.layoutString,
            // A dated read is the widest footer; with large system fonts it takes the smallest style.
            typography = if (deviceConfiguration.hasLargeFont && state.lastReadText.length > 9) Typography.BODY_EXTRA_SMALL else Typography.LABEL_SMALL,
            color = color.argb,
            maxLines = 1,
        ),
        verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER,
    )
    val description = LayoutModifier.contentDescription(
        if (state.lastReadText == "No data yet") "No data yet. Refresh."
        else "Last read from Home Assistant ${state.lastReadText}. Refresh."
    )
    val modifier = if (refreshId != null) description.clickable(clickable(action = loadAction(), id = refreshId)) else description
    // At least 96 x 48 dp, growing if an older read needs room for its date.
    val minWidth = WrappedDimensionProp.Builder().setMinimumSize(DpProp.Builder(TAP_TARGET_DP * 2).build()).build()
    return box(
        content,
        width = minWidth,
        height = TAP_TARGET_DP.dp,
        modifier = modifier,
        horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER,
    )
}

private fun MaterialScope.setupContent(state: VehicleViewState, activity: ComponentName, accent: Accent): LayoutElement {
    val openSetup = clickable(action = launch(activity, NavHint.DEST_SETUP), id = "setup")
    val button = box(
        text(text = "Set up".layoutString, typography = Typography.LABEL_LARGE, color = accent.onColor, maxLines = 1),
        height = TAP_TARGET_DP.dp,
        modifier = LayoutModifier
            .clickable(openSetup)
            .background(accent.color)
            .clip(TAP_TARGET_DP / 2)
            .padding(horizontal = 24f, vertical = 0f)
            .contentDescription(state.contentDescription),
        horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        verticalAlignment = LayoutElementBuilders.VERTICAL_ALIGN_CENTER,
    )
    return column(
        text(text = "Rivian".layoutString, typography = Typography.TITLE_LARGE, color = TileColors.WHITE.argb, maxLines = 1),
        spacer(height = 2f.dp),
        // A fixed width well inside the circle, so longer text wraps instead of meeting the ring.
        box(
            text(
                text = state.status.text.layoutString,
                typography = Typography.BODY_SMALL,
                color = TileColors.SECONDARY.argb,
                maxLines = 2,
            ),
            width = (deviceConfiguration.screenWidthDp * 0.7f).dp,
            horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        ),
        spacer(height = 8f.dp),
        button,
        horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
    )
}

private fun MaterialScope.tileIcon(@DrawableRes drawable: Int, sizeDp: Float, color: Long): LayoutElement =
    icon(
        resource = imageResource(androidImage = androidImageResource(drawable)),
        width = sizeDp.dp,
        height = sizeDp.dp,
        tintColor = color.argb,
    )

/** Opens the app at a screen. The extras name a destination and at most a control: never an action. */
private fun launch(activity: ComponentName, dest: String, control: ControlId? = null): ActionBuilders.LaunchAction {
    val extras = buildMap<String, ActionBuilders.AndroidExtra> {
        put(NavHint.EXTRA_DEST, ActionBuilders.stringExtra(dest))
        if (control != null) put(NavHint.EXTRA_CONTROL, ActionBuilders.stringExtra(control.name))
    }
    return ActionBuilders.launchAction(activity, extras)
}
