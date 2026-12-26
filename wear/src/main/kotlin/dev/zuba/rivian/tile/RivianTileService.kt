package dev.zuba.rivian.tile

import android.content.ComponentName
import android.content.Context
import androidx.wear.protolayout.LayoutElementBuilders.Layout
import androidx.wear.protolayout.TimelineBuilders.TimeInterval
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.TimelineBuilders.TimelineEntry
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.types.argb
import androidx.wear.tiles.EventBuilders.TileRemoveEvent
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.container
import dev.zuba.rivian.ui.MainActivity
import java.time.Instant

/**
 * The tile in the watch carousel. It is only a shell: [TileController] decides what a
 * request means and [rivianTileLayout] draws the result.
 */
class RivianTileService : Material3TileService(
    // Black, white and one accent, regardless of the watch's system theme. The service is built
    // before the stored accent can be read, so the scheme carries the default; the layout names
    // every color it draws and takes the chosen accent from the model.
    allowDynamicTheme = false,
    defaultColorScheme = ColorScheme(
        primary = Accent.DEFAULT.color,
        onPrimary = Accent.DEFAULT.onColor,
        background = 0xFF000000L.argb,
        onBackground = TileColors.WHITE.argb,
        onSurface = TileColors.WHITE.argb,
    ),
) {
    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val service: Context = this@RivianTileService
        // Being asked for a tile means one is installed; background reads may run.
        service.container.sync.onTileActive()
        val model = service.container.tileController.onRequest(
            requestParams.currentState.lastClickableId,
            requestParams.deviceConfiguration.rendererSchemaVersion,
        )
        return buildTile(model, service.container.clock.instant(), ComponentName(service, MainActivity::class.java))
    }

    override fun onTileRemoveEvent(requestParams: TileRemoveEvent) {
        container.sync.onTileRemoved()
    }
}

/**
 * Wraps the layout in a timeline. While data is fresh the timeline has two entries: the live
 * layout, valid until [dev.zuba.rivian.domain.VehicleViewState.staleAt], and a stale fallback
 * that takes over at that moment even if the system never asks for a redraw.
 */
internal fun MaterialScope.buildTile(model: TileModel, now: Instant, activity: ComponentName): Tile {
    val staleAt = model.state.staleAt
    val staleState = model.staleState
    val timeline = Timeline.Builder()
    if (staleAt != null && staleState != null && staleAt.isAfter(now)) {
        timeline.addTimelineEntry(
            TimelineEntry.Builder()
                .setLayout(Layout.fromLayoutElement(rivianTileLayout(model.state, model.actionIds, model.refreshId, activity, model.accent, model.name)))
                .setValidity(
                    TimeInterval.Builder()
                        .setStartMillis(now.toEpochMilli())
                        .setEndMillis(staleAt.toEpochMilli())
                        .build()
                )
                .build()
        )
        // No validity means "default": shown whenever no other entry applies. The stale state
        // offers no single-tap actions, so it carries no action IDs.
        timeline.addTimelineEntry(
            TimelineEntry.Builder()
                .setLayout(Layout.fromLayoutElement(rivianTileLayout(staleState, emptyMap(), model.refreshId, activity, model.accent, model.name)))
                .build()
        )
    } else {
        timeline.addTimelineEntry(
            TimelineEntry.Builder()
                .setLayout(Layout.fromLayoutElement(rivianTileLayout(model.state, model.actionIds, model.refreshId, activity, model.accent, model.name)))
                .build()
        )
    }
    return Tile.Builder().setTileTimeline(timeline.build()).build()
}
