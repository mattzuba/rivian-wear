package dev.zuba.rivian.tile

import androidx.wear.protolayout.expression.VersionBuilders.VersionInfo
import java.time.Duration
import dev.zuba.rivian.data.TapGrant
import dev.zuba.rivian.data.TapTokenStore
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.AccentStore
import dev.zuba.rivian.domain.CommandCoordinator
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.DeviceSecurity
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.ReadTimeFormatter
import dev.zuba.rivian.domain.STALE_AFTER
import dev.zuba.rivian.domain.VehicleRepository
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import java.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the tile layout needs for one request. */
data class TileModel(
    val state: VehicleViewState,
    /** Shown from [VehicleViewState.staleAt] onward if nothing redraws the tile before then. */
    val staleState: VehicleViewState?,
    /** Clickable IDs for controls that are safe to send with one tap. Absent means "open the app instead". */
    val actionIds: Map<ControlId, String>,
    val refreshId: String,
    /** Appearance only. It is read after every decision above has been made and changes none of them. */
    val accent: Accent,
    /** The vehicle's name to draw along the bottom, before any shortening, or null to draw none. See [tileName]. */
    val name: String?,
)

/** The first renderer that can draw curved text counterclockwise. */
private val UPRIGHT_CURVED_TEXT: VersionInfo = VersionInfo.Builder().setMajor(1).setMinor(300).build()

/**
 * The name the tile shows for [state], if [renderer] can draw it. Along the bottom of the circle
 * letters stand upright only when drawn counterclockwise; an older renderer ignores that and
 * would draw them upside down, so there the tile goes without. Details shows the name anyway.
 *
 * A request that does not say its renderer's version reads as 1.0, so it gets no name either.
 */
internal fun tileName(state: VehicleViewState, renderer: VersionInfo): String? =
    state.vehicleName?.takeIf { renderer >= UPRIGHT_CURVED_TEXT }

/**
 * The tile's only logic, kept out of the service so it can be tested without a renderer.
 *
 * A request with no click ID just draws cached data: it never reads the network and never
 * sends anything. A click ID does something only if it matches an unused, unexpired grant
 * issued by the most recent draw.
 */
/** How long a drawn tile's refresh tap stays usable. Action taps expire sooner, with the data. */
private val REFRESH_TOKEN_LIFETIME: Duration = Duration.ofDays(7)

class TileController(
    private val repository: VehicleRepository,
    private val coordinator: CommandCoordinator,
    private val security: DeviceSecurity,
    private val tokens: TapTokenStore,
    private val clock: Clock,
    private val accents: AccentStore,
    private val timeFormatter: () -> ReadTimeFormatter,
) {
    /** @param renderer the schema version the watch's tile renderer says it supports */
    suspend fun onRequest(lastClickableId: String?, renderer: VersionInfo): TileModel {
        // A new process may owe follow-up reads for an earlier request. Reads only.
        coordinator.resumeObservation()
        if (!lastClickableId.isNullOrEmpty()) handleClick(lastClickableId)

        val now = clock.instant()
        val data = repository.cached()
        val formatter = timeFormatter()
        val secure = security.isSecuredAndUnlocked()
        val state = ViewStateReducer.reduce(data, coordinator.status.value, now, secure, formatter)
        val staleState = state.staleAt?.let { ViewStateReducer.reduce(data, coordinator.status.value, it, secure, formatter) }

        // Grants die when the data they were drawn from goes stale, whichever comes first.
        val expiresAt = state.staleAt ?: now.plus(STALE_AFTER)
        val grants = mutableMapOf<String, TapGrant>()
        val actionIds = mutableMapOf<ControlId, String>()
        for (control in state.tileControls) {
            val press = control.press
            if (press is Press.OneTap && !control.busy) {
                val token = TapTokenStore.newToken()
                grants[token] = TapGrant(control.id, press.action, expiresAt)
                actionIds[control.id] = ACTION_PREFIX + token
            }
        }
        val refreshToken = TapTokenStore.newToken()
        // Refresh only reads, and it is what recovers a stale tile, so it must outlive the
        // moment the data goes stale. It is still single-use, so a replay cannot loop.
        grants[refreshToken] = TapGrant.refresh(now.plus(REFRESH_TOKEN_LIFETIME))
        // Every earlier ID stops working here, so an old layout can never act on new state.
        tokens.replaceAll(grants)

        return TileModel(state, staleState, actionIds, REFRESH_PREFIX + refreshToken, accents.accent.first(), tileName(state, renderer))
    }

    private suspend fun handleClick(id: String) {
        val token = when {
            id.startsWith(ACTION_PREFIX) -> id.removePrefix(ACTION_PREFIX)
            id.startsWith(REFRESH_PREFIX) -> id.removePrefix(REFRESH_PREFIX)
            else -> return
        }
        // Unknown, already used or expired: a replayed or restored click. Draw and do nothing else.
        val grant = tokens.consume(token, clock.instant()) ?: return
        val control = grant.control
        val action = grant.action
        if (control == null || action == null) {
            coordinator.freshCheck()
        } else if (id.startsWith(ACTION_PREFIX)) {
            // The coordinator re-reads and only sends if this exact action is still what the control offers.
            // The system will not wait long for a tile. The press itself carries on in the app's
            // scope either way, and the tile is redrawn when its status changes.
            withTimeoutOrNull(PRESS_WAIT.toMillis()) { coordinator.press(control, action, confirmed = false) }
        }
    }

    companion object {
        const val ACTION_PREFIX = "a:"
        const val REFRESH_PREFIX = "r:"
        /** How long one tile request waits for a press before drawing what it has. */
        val PRESS_WAIT: Duration = Duration.ofSeconds(5)
    }
}
