package dev.zuba.rivian.demo

import android.content.ComponentName
import android.content.Context
import androidx.wear.protolayout.LayoutElementBuilders.Layout
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tooling.preview.Preview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.ReadTimeFormatter
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.tile.rivianTileLayout
import dev.zuba.rivian.tile.tileName
import dev.zuba.rivian.ui.MainActivity
import java.time.Instant
import java.time.ZoneOffset

/*
 * Android Studio tile previews, drawn from the same demo fixtures and the same layout code the
 * tile service uses. Open this file in Studio and use the split or design view. Two sizes each:
 * small round (192 dp) and large round (227 dp, close to the 45 mm Pixel Watch).
 */

private const val SMALL = "id:wearos_small_round"
private const val LARGE = "id:wearos_large_round"
private val PREVIEW_NOW: Instant = Instant.parse("2026-12-16T16:12:00Z")

private fun preview(context: Context, scenarioId: String, command: CommandStatus = CommandStatus.Idle): TilePreviewData {
    val scenario = DemoScenarios.byId(scenarioId)
    val data = VehicleData(
        setup = if (scenario.configured) SetupState.CONFIGURED else SetupState.NOT_CONFIGURED,
        snapshot = scenario.snapshot,
        lastReadAt = PREVIEW_NOW.minus(scenario.readAge),
        readIssue = scenario.readIssue,
    )
    val state = ViewStateReducer.reduce(data, command, PREVIEW_NOW, deviceSecure = true, ReadTimeFormatter(ZoneOffset.UTC))
    val scope = ProtoLayoutScope()
    return TilePreviewData(onTileResourceRequest = { scope.collectResources() }) { request ->
        val actionIds = state.tileControls.filter { it.press is Press.OneTap }.associate { it.id to "a:preview" }
        val layout = materialScopeWithResources(context, scope, request.deviceConfiguration, allowDynamicTheme = false) {
            rivianTileLayout(state, actionIds, "r:preview", ComponentName(context, MainActivity::class.java), Accent.DEFAULT,
                tileName(state, request.deviceConfiguration.rendererSchemaVersion))
        }
        Tile.Builder().setTileTimeline(Timeline.fromLayoutElement(layout)).build()
    }
}

@Preview(name = "Parked", device = LARGE)
@Preview(name = "Parked", device = SMALL)
internal fun parkedPreview(context: Context) = preview(context, "r2_parked_hot")

@Preview(name = "Charging", device = LARGE)
@Preview(name = "Charging", device = SMALL)
internal fun chargingPreview(context: Context) = preview(context, "r2_charging")

@Preview(name = "Unlocked", device = LARGE)
@Preview(name = "Unlocked", device = SMALL)
internal fun unlockedPreview(context: Context) = preview(context, "r2_unlocked")

@Preview(name = "Climate running", device = LARGE)
@Preview(name = "Climate running", device = SMALL)
internal fun climatePreview(context: Context) = preview(context, "r2_climate_on")

@Preview(name = "HA offline", device = LARGE)
@Preview(name = "HA offline", device = SMALL)
internal fun offlinePreview(context: Context) = preview(context, "ha_offline")

@Preview(name = "Vehicle data stale", device = LARGE)
@Preview(name = "Vehicle data stale", device = SMALL)
internal fun stalePreview(context: Context) = preview(context, "stale_vehicle")

@Preview(name = "Not confirmed", device = LARGE)
@Preview(name = "Not confirmed", device = SMALL)
internal fun notConfirmedPreview(context: Context) =
    preview(context, "not_confirmed", CommandStatus.NotConfirmed(VehicleAction.LOCK))

@Preview(name = "Not set up", device = LARGE)
@Preview(name = "Not set up", device = SMALL)
internal fun setupPreview(context: Context) = preview(context, DemoScenarios.NOT_CONFIGURED_ID)

@Preview(name = "Large font", device = SMALL, fontScale = 1.3f)
internal fun largeFontPreview(context: Context) = preview(context, "r2_charging")
