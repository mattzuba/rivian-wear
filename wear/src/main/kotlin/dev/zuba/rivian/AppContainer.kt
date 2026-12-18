package dev.zuba.rivian

import android.content.Context
import android.text.format.DateFormat
import androidx.wear.tiles.TileService
import dev.zuba.rivian.data.TapTokenStore
import dev.zuba.rivian.domain.BackgroundSync
import dev.zuba.rivian.domain.CommandCoordinator
import dev.zuba.rivian.domain.CommandSwitch
import dev.zuba.rivian.domain.DeviceSecurity
import dev.zuba.rivian.domain.ObservationKeeper
import dev.zuba.rivian.domain.ObservationStore
import dev.zuba.rivian.domain.ReadTimeFormatter
import dev.zuba.rivian.domain.ServerSession
import dev.zuba.rivian.domain.VehicleRepository
import dev.zuba.rivian.tile.RivianTileService
import dev.zuba.rivian.tile.TileController
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Hand-wired dependencies. Small enough that a DI framework would only add weight. */
class AppContainer(
    private val appContext: Context,
    val repository: VehicleRepository,
    val session: ServerSession,
    val security: DeviceSecurity,
    val tokens: TapTokenStore,
    val clock: Clock,
    val scope: CoroutineScope,
    val sync: BackgroundSync = BackgroundSync.None,
    val commands: CommandSwitch = CommandSwitch.None,
    observations: ObservationStore = ObservationStore.InMemory(),
    keeper: ObservationKeeper = ObservationKeeper.None,
) {
    val coordinator = CommandCoordinator(repository, security, clock, scope, observations = observations, keeper = keeper)

    val tileController = TileController(repository, coordinator, security, tokens, clock, ::timeFormatter)

    fun timeFormatter(): ReadTimeFormatter =
        ReadTimeFormatter(ZoneId.systemDefault(), DateFormat.is24HourFormat(appContext))

    /** Redraw the tile whenever cached data or the command banner changes. Rendering itself changes neither. */
    fun start() {
        // Follow-up reads owed from before a restart. Reads only.
        scope.launch { coordinator.resumeObservation() }
        scope.launch {
            combine(repository.data, coordinator.status) { data, status -> data to status }
                .drop(1)
                .collect { requestTileUpdate() }
        }
    }

    fun requestTileUpdate() {
        TileService.getUpdater(appContext).requestUpdate(RivianTileService::class.java)
    }
}
