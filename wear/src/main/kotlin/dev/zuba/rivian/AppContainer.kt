package dev.zuba.rivian

import android.content.Context
import android.text.format.DateFormat
import androidx.wear.tiles.TileService
import dev.zuba.rivian.data.TapTokenStore
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.AccentStore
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    val accents: AccentStore = AccentStore.InMemory(),
) {
    val coordinator = CommandCoordinator(repository, security, clock, scope, observations = observations, keeper = keeper)

    val tileController = TileController(repository, coordinator, security, tokens, clock, accents, ::timeFormatter)

    private val lastAccent = MutableStateFlow(Accent.DEFAULT)

    /** The accent as last read from storage, so a screen opens in it instead of starting in the default. */
    val accent: StateFlow<Accent> = lastAccent

    fun timeFormatter(): ReadTimeFormatter =
        ReadTimeFormatter(ZoneId.systemDefault(), DateFormat.is24HourFormat(appContext))

    /** Redraw the tile whenever cached data, the command banner or the accent changes. Rendering itself changes none of them. */
    fun start() {
        // Follow-up reads owed from before a restart. Reads only.
        scope.launch { coordinator.resumeObservation() }
        scope.launch {
            combine(repository.data, coordinator.status, accents.accent) { data, status, accent ->
                lastAccent.value = accent
                Triple(data, status, accent)
            }
                .drop(1)
                .collect { requestTileUpdate() }
        }
    }

    fun requestTileUpdate() {
        TileService.getUpdater(appContext).requestUpdate(RivianTileService::class.java)
    }
}
