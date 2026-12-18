package dev.zuba.rivian.domain

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** After this long without a successful read, values are shown as stale and controls are status only. */
val STALE_AFTER: Duration = Duration.ofMinutes(30)

/** How many controls the tile shows. The rest live on the details screen. */
const val TILE_CONTROL_SLOTS = 2

/** The only controls that may ever take a tile slot. Heat and alarm stay on the details screen. */
private val TILE_ELIGIBLE = setOf(ControlId.CLIMATE, ControlId.LOCK, ControlId.REAR, ControlId.FRUNK)

/** "11.5 kW", "48 kW", "150 kW": one decimal only where it says something. */
internal fun formatPower(kw: Double): String {
    val tenths = Math.round(kw * 10)
    return if (tenths >= 1000 || tenths % 10 == 0L) "${Math.round(kw)} kW" else "${tenths / 10}.${tenths % 10} kW"
}

/** Degrees of battery ring to fill, clockwise from 12 o'clock. Null (unknown) means draw no progress at all. */
fun ringSweepDegrees(fraction: Float?): Float? =
    fraction?.takeIf { !it.isNaN() }?.coerceIn(0f, 1f)?.let { it * 360f }

data class StatusLine(val text: String, val warning: Boolean = false)

data class DetailRow(val label: String, val value: String)

/**
 * Renderer-independent description of what to show. The tile and the Compose screens
 * both draw this and add no logic of their own.
 */
data class VehicleViewState(
    val needsSetup: Boolean,
    /** 0..1 for the battery ring, or null for "unknown": draw the empty track only. */
    val ringFraction: Float?,
    val headline: String,
    val status: StatusLine,
    /** Time of the last successful Home Assistant read, e.g. "4:12 PM" or "Dec 14, 4:12 PM". */
    val lastReadText: String,
    val lastReadWarning: Boolean,
    /** Every control this vehicle has, in fixed order. */
    val controls: List<ControlUi>,
    /** The subset shown on the tile, in the same fixed order. */
    val tileControls: List<ControlUi>,
    val details: List<DetailRow>,
    /** Why controls are status only, when that needs explaining on the details screen. */
    val controlsNote: String?,
    /** When this state must be replaced by its stale fallback even if nothing redraws it. */
    val staleAt: Instant?,
    val contentDescription: String,
)

/** Formats the last-read time. Injected so tests and 24-hour watches behave predictably. */
class ReadTimeFormatter(
    private val zone: ZoneId,
    private val use24Hour: Boolean = false,
    private val locale: Locale = Locale.US,
) {
    fun format(readAt: Instant, now: Instant): String {
        val time = DateTimeFormatter.ofPattern(if (use24Hour) "H:mm" else "h:mm a", locale)
        val read = readAt.atZone(zone)
        val sameDay = read.toLocalDate() == now.atZone(zone).toLocalDate()
        return if (sameDay) time.format(read) else DateTimeFormatter.ofPattern("MMM d", locale).format(read) + ", " + time.format(read)
    }
}

object ViewStateReducer {

    /** Whether the data is good enough to offer commands at all. */
    fun dataTrusted(data: VehicleData, now: Instant): Boolean {
        val snapshot = data.snapshot ?: return false
        val readAt = data.lastReadAt ?: return false
        return data.setup == SetupState.CONFIGURED &&
            data.readIssue == null &&
            snapshot.schemaSupported &&
            snapshot.health == VehicleHealth.OK &&
            Duration.between(readAt, now) < STALE_AFTER
    }

    fun gate(data: VehicleData, command: CommandStatus, now: Instant, deviceSecure: Boolean): CommandGate =
        CommandGate(
            dataTrusted = dataTrusted(data, now),
            deviceSecure = deviceSecure,
            // An unconfirmed command blocks further attempts until a fresh check resolves it.
            commandInFlight = command is CommandStatus.Pending || command is CommandStatus.NotConfirmed,
            pendingAction = (command as? CommandStatus.Pending)?.action,
        )

    fun reduce(
        data: VehicleData,
        command: CommandStatus,
        now: Instant,
        deviceSecure: Boolean,
        timeFormatter: ReadTimeFormatter,
    ): VehicleViewState {
        if (data.setup == SetupState.NOT_CONFIGURED) {
            return VehicleViewState(
                needsSetup = true,
                ringFraction = null,
                headline = "Set up",
                status = StatusLine("Connect to Home Assistant"),
                lastReadText = "",
                lastReadWarning = false,
                controls = emptyList(),
                tileControls = emptyList(),
                details = emptyList(),
                controlsNote = null,
                staleAt = null,
                contentDescription = "Rivian. Not set up. Tap to connect to Home Assistant.",
            )
        }

        val snapshot = data.snapshot
        val gate = gate(data, command, now, deviceSecure)
        val controls = snapshot?.let { ControlDecisions.all(it, gate) }.orEmpty()
        val battery = snapshot?.batteryPct?.takeIf { it in 0..100 }
        val range = snapshot?.rangeValue?.takeIf { it >= 0 }?.let { value ->
            snapshot.rangeUnit?.let { "$value ${it.label}" }
        }
        val headline = listOfNotNull(battery?.let { "$it%" } ?: "—", range).joinToString(" · ")

        val readAt = data.lastReadAt
        val readIsOld = readAt == null || Duration.between(readAt, now) >= STALE_AFTER
        val status = statusLine(data, command, readIsOld)
        val lastRead = readAt?.let { timeFormatter.format(it, now) } ?: "No data yet"

        val controlsNote = when {
            controls.isEmpty() -> null
            !deviceSecure -> "Set a screen lock on this watch and unlock it to use controls."
            !gate.dataTrusted -> "Controls are off until fresh vehicle data arrives."
            else -> null
        }

        return VehicleViewState(
            needsSetup = false,
            ringFraction = battery?.let { it / 100f },
            headline = headline,
            status = status,
            lastReadText = lastRead,
            lastReadWarning = readIsOld || data.readIssue != null,
            controls = controls,
            tileControls = controls.filter { it.id in TILE_ELIGIBLE }.take(TILE_CONTROL_SLOTS),
            details = snapshot?.let(::detailRows).orEmpty(),
            controlsNote = controlsNote,
            staleAt = readAt?.takeIf { !readIsOld }?.plus(STALE_AFTER),
            contentDescription = buildString {
                append("Rivian. ")
                append(if (battery != null) "Battery $battery percent" else "Battery unknown")
                if (range != null) append(", range $range")
                append(". ").append(status.text).append(". ")
                append(if (readAt != null) "Last read $lastRead." else "No data yet.")
            },
        )
    }

    /** Warnings outrank secondary data. Only the first matching line is shown. */
    private fun statusLine(data: VehicleData, command: CommandStatus, readIsOld: Boolean): StatusLine {
        when (command) {
            is CommandStatus.Pending -> return StatusLine(pendingText(command.action))
            is CommandStatus.NotConfirmed -> return StatusLine("Not confirmed • Check status", warning = true)
            is CommandStatus.Rejected -> return StatusLine("Not sent • ${command.reason}", warning = true)
            is CommandStatus.Offline -> return StatusLine("Not sent • HA offline", warning = true)
            else -> Unit
        }
        when (data.readIssue) {
            ReadIssue.AUTH_EXPIRED -> return StatusLine("Sign in again", warning = true)
            ReadIssue.PROXY_AUTH -> return StatusLine("Blocked by proxy sign-in", warning = true)
            ReadIssue.MISSING_PACKAGE -> return StatusLine("HA package missing", warning = true)
            ReadIssue.RATE_LIMITED -> return StatusLine("HA busy • Try later", warning = true)
            ReadIssue.OFFLINE -> return StatusLine("HA offline", warning = true)
            ReadIssue.BAD_RESPONSE -> return StatusLine("Unexpected HA reply", warning = true)
            null -> Unit
        }
        val snapshot = data.snapshot ?: return StatusLine("No vehicle data", warning = true)
        if (!snapshot.schemaSupported) {
            // A newer package needs a newer app; anything else means the package itself is off.
            val text = if (snapshot.schemaVersion > SUPPORTED_SCHEMA_VERSION) "Update this app" else "Check HA package"
            return StatusLine(text, warning = true)
        }
        if (readIsOld) return StatusLine("Not updated recently", warning = true)
        when (snapshot.health) {
            VehicleHealth.STALE -> return StatusLine("Vehicle data stale", warning = true)
            VehicleHealth.UNKNOWN -> return StatusLine("Freshness unknown", warning = true)
            VehicleHealth.OK -> Unit
        }
        val lock = when (snapshot.lockState) {
            LockState.LOCKED -> "Locked"
            LockState.UNLOCKED -> "Unlocked"
            LockState.LOCKING -> "Locking…"
            LockState.UNLOCKING -> "Unlocking…"
            LockState.JAMMED -> "Lock jammed"
            LockState.UNKNOWN, null -> null
        }
        val power = chargingPower(snapshot)
        val charge = when (snapshot.chargeState) {
            ChargeState.CHARGING -> power?.let { "Charging $it" } ?: "Charging"
            ChargeState.PLUGGED_IDLE -> "Plugged in"
            ChargeState.COMPLETE -> "Charged"
            ChargeState.FAULT -> "Charge fault"
            ChargeState.UNPLUGGED, ChargeState.UNKNOWN, null -> null
        }
        // With a charging speed the line is too wide for a round tile, so it uses the two-part
        // separator and the tile gives each part its own line.
        val separator = if (power != null) " • " else " · "
        val text = listOfNotNull(lock, charge).joinToString(separator).ifEmpty { "No status reported" }
        val warning = snapshot.chargeState == ChargeState.FAULT || snapshot.lockState == LockState.JAMMED
        return StatusLine(text, warning)
    }

    private fun pendingText(action: VehicleAction): String = when (action) {
        VehicleAction.CLIMATE_START -> "Starting climate…"
        VehicleAction.CLIMATE_STOP -> "Stopping climate…"
        VehicleAction.LOCK -> "Locking…"
        VehicleAction.UNLOCK -> "Unlocking…"
        VehicleAction.LIFTGATE_OPEN -> "Opening liftgate…"
        VehicleAction.LIFTGATE_CLOSE -> "Closing liftgate…"
        VehicleAction.TAILGATE_DROP -> "Dropping tailgate…"
        VehicleAction.FRUNK_OPEN -> "Opening frunk…"
        VehicleAction.STEERING_HEAT_ON -> "Starting wheel heat…"
        VehicleAction.STEERING_HEAT_OFF -> "Stopping wheel heat…"
        VehicleAction.DRIVER_SEAT_HEAT_ON -> "Starting seat heat…"
        VehicleAction.DRIVER_SEAT_HEAT_OFF -> "Stopping seat heat…"
        VehicleAction.ALARM_ON -> "Sounding alarm…"
        VehicleAction.ALARM_OFF -> "Stopping alarm…"
    }

    /** Charging power as text, only while charging and only when something is flowing. */
    private fun chargingPower(s: VehicleSnapshot): String? =
        s.chargePowerKw?.takeIf { s.chargeState == ChargeState.CHARGING && it >= 0.05 }?.let(::formatPower)

    /** Only fields that were actually reported, each with an explicit unit. */
    private fun detailRows(s: VehicleSnapshot): List<DetailRow> = buildList {
        val unit = s.tempUnit?.label
        if (s.cabinTemp != null && unit != null) add(DetailRow("Cabin", "${s.cabinTemp}$unit"))
        if (s.targetTemp != null && unit != null) add(DetailRow("Climate target", "${s.targetTemp}$unit"))
        when (s.chargeState) {
            ChargeState.UNPLUGGED -> add(DetailRow("Charger", "Unplugged"))
            ChargeState.PLUGGED_IDLE -> add(DetailRow("Charger", "Plugged in, not charging"))
            ChargeState.CHARGING -> add(DetailRow("Charger", "Charging"))
            ChargeState.COMPLETE -> add(DetailRow("Charger", "Charging complete"))
            ChargeState.FAULT -> add(DetailRow("Charger", "Fault"))
            ChargeState.UNKNOWN, null -> Unit
        }
        s.chargeLimitPct?.takeIf { it in 1..100 }?.let { add(DetailRow("Charge to", "$it%")) }
        chargingPower(s)?.let { add(DetailRow("Charging speed", it)) }
        if (s.chargeState == ChargeState.CHARGING) {
            s.chargeMinutesLeft?.takeIf { it > 0 }?.let { add(DetailRow("Time left", formatMinutes(it))) }
        }
        s.vehicleModel?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Model", it)) }
        s.softwareVersion?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Software", it)) }
    }

    private fun formatMinutes(minutes: Int): String =
        if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}
