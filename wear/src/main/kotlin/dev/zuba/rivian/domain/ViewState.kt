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

/** How long the pulsing tip is, in degrees of the ring. */
const val RING_TIP_DEGREES = 8f

/** The stretch of ring the pulsing tip covers, both clockwise and in degrees, starting from 12 o'clock. */
data class RingTip(val startDegrees: Float, val sweepDegrees: Float)

/**
 * The tip that pulses just past the end of the charge while charging. Near full it is only the
 * gap that is left, so it never reaches the start of the ring. Null when the ring is full or
 * the charge is unknown: then there is nowhere to put one.
 */
fun ringTip(fraction: Float?): RingTip? {
    val end = ringSweepDegrees(fraction)?.takeIf { it < 360f } ?: return null
    return RingTip(startDegrees = end, sweepDegrees = minOf(RING_TIP_DEGREES, 360f - end))
}

/** How long the white tick at the charge limit is, in degrees of the ring. */
const val RING_MARK_DEGREES = 2f

/** How long the black gap on each side of the tick is, in degrees of the ring. */
const val RING_MARK_GAP_DEGREES = 1f

/** The tick at the charge limit, and the longer stretch that is black behind it. Clockwise, in degrees from 12 o'clock. */
data class RingMark(
    val startDegrees: Float,
    val sweepDegrees: Float,
    val gapStartDegrees: Float,
    val gapSweepDegrees: Float,
)

/**
 * The mark for a charge limit of [limitFraction], centered on the limit. Null without a limit,
 * and for one at the top of the ring, which needs no mark.
 */
fun ringMark(limitFraction: Float?): RingMark? {
    val center = ringSweepDegrees(limitFraction)?.takeIf { it > 0f && it < 360f } ?: return null
    val half = RING_MARK_DEGREES / 2
    return RingMark(
        startDegrees = center - half,
        sweepDegrees = RING_MARK_DEGREES,
        gapStartDegrees = center - half - RING_MARK_GAP_DEGREES,
        gapSweepDegrees = RING_MARK_DEGREES + 2 * RING_MARK_GAP_DEGREES,
    )
}

data class StatusLine(
    /** One message, or two joined by " • ". Draw [parts], so that the separator itself never shows. */
    val text: String,
    val warning: Boolean = false,
    /** The same in words, for where [text] is too short to make sense read aloud. */
    val spoken: String = text,
) {
    /** What to draw: one line, or two that go under each other because both do not fit beside each other on a round screen. */
    val parts: List<String> get() = text.split(" • ", limit = 2)
}

data class DetailRow(val label: String, val value: String)

/**
 * The vehicle's Wi-Fi and cellular links as it last reported them. These are not live: an
 * asleep or unreachable vehicle keeps its last values, and the screen's status line and
 * last-read time say how far to trust them.
 */
data class ConnectivityUi(
    /** One short line for the button that opens the screen: the links in use, e.g. "Wi-Fi · Cellular". */
    val summary: String,
    val wifi: List<DetailRow>,
    val cellular: List<DetailRow>,
)

/** Which outline the tire and door screens draw. */
enum class BodyShape { SUV, PICKUP }

/** One tire, ready to draw. */
data class TireUi(
    val position: TirePosition,
    /** The pressure without its unit, or "—" when it was not reported. */
    val figure: String,
    /** What the vehicle warns about, e.g. "Check now". Null when it warns about nothing, or says nothing. */
    val statusText: String?,
    val warning: Boolean,
    /** The whole tire in words, e.g. "Rear left, 36 psi, check now". */
    val spoken: String,
)

/**
 * The vehicle's tires as it last reported them; not live, like [ConnectivityUi]. Only the
 * vehicle's own status makes a warning: no figure is ever judged here.
 */
data class TiresUi(
    /** Names the unit once for all four figures, e.g. "Tires · psi". */
    val title: String,
    /** One short line for the button that opens the screen. */
    val summary: String,
    val warning: Boolean,
    val body: BodyShape,
    /** Always all four, in [TirePosition] order. */
    val tires: List<TireUi>,
)

/** Everything on the door screen that opens, in the order it is listed. */
enum class Opening { FRONT_LEFT_DOOR, FRONT_RIGHT_DOOR, REAR_LEFT_DOOR, REAR_RIGHT_DOOR, FRUNK, REAR }

/** One door, the frunk or the rear, ready to draw. */
data class OpeningUi(
    val opening: Opening,
    /** Its name where its place beside the vehicle does not already say which one it is: "Frunk", "Liftgate". Null for a door. */
    val caption: String?,
    /** "Open", "Closed", "Opening…", "Closing…", or "—" when it was not reported. */
    val text: String,
    /** False means [text] is "—": draw it closed but dimmed, because nobody said that it is. */
    val reported: Boolean,
    /** Open or moving. A state, not a warning, also on a locked vehicle. */
    val open: Boolean,
    /** The whole thing in words, e.g. "Front left door, open". */
    val spoken: String,
)

/** What is open on the vehicle, as it last reported it; not live, like [ConnectivityUi]. */
data class DoorsUi(
    /** One short line for the button that opens the screen. */
    val summary: String,
    val body: BodyShape,
    /** The four doors, the frunk, and the rear if the vehicle has one, in [Opening] order. */
    val openings: List<OpeningUi>,
)

/**
 * Renderer-independent description of what to show. The tile and the Compose screens
 * both draw this and add no logic of their own.
 */
data class VehicleViewState(
    val needsSetup: Boolean,
    /** What the owner calls the vehicle, whole. Null when nothing reported a name: then nothing is shown in its place. */
    val vehicleName: String? = null,
    /** 0..1 for the battery ring, or null for "unknown": draw the empty track only. */
    val ringFraction: Float?,
    /** Whether the ring shows that the battery is filling. True only while a charge that is known and trusted is charging. */
    val ringCharging: Boolean = false,
    /** The charge limit to mark on the ring, above 0 and below 1. Null for no mark: the charge or the limit is unknown, or the limit is 100%. */
    val ringLimitFraction: Float? = null,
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
    /** Null when the Home Assistant package reports nothing about connectivity: no button, no screen. */
    val connectivity: ConnectivityUi? = null,
    /** Null when no tire pressure and no tire status is reported: no button, no screen. */
    val tires: TiresUi? = null,
    /** Null when none of the four doors is reported, whatever the frunk and rear say: no button, no screen. */
    val doors: DoorsUi? = null,
    /** Why controls are status only, when that needs explaining on the details screen. */
    val controlsNote: String?,
    /** When this state must be replaced by its stale fallback even if nothing redraws it. */
    val staleAt: Instant?,
    val contentDescription: String,
)

/** Formats the last-read time and the time charging will finish. Injected so tests and 24-hour watches behave predictably. */
class ReadTimeFormatter(
    private val zone: ZoneId,
    private val use24Hour: Boolean = false,
    private val locale: Locale = Locale.US,
) {
    private val time = DateTimeFormatter.ofPattern(if (use24Hour) "H:mm" else "h:mm a", locale)

    /** The time alone, whatever day it is on. Only for a moment less than a day away. */
    fun formatTime(at: Instant): String = time.format(at.atZone(zone))

    fun format(readAt: Instant, now: Instant): String {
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
        val limit = snapshot?.let(::chargeLimit)
        val range = snapshot?.rangeValue?.takeIf { it >= 0 }?.let { value ->
            snapshot.rangeUnit?.let { "$value ${it.label}" }
        }
        val headline = listOfNotNull(battery?.let { "$it%" } ?: "—", range).joinToString(" · ")

        val readAt = data.lastReadAt
        val readIsOld = readAt == null || Duration.between(readAt, now) >= STALE_AFTER
        val status = statusLine(data, command, readAt, readIsOld, now, timeFormatter)
        val lastRead = readAt?.let { timeFormatter.format(it, now) } ?: "No data yet"

        val name = snapshot?.vehicleName?.takeIf { it.isNotBlank() }

        val controlsNote = when {
            controls.isEmpty() -> null
            !deviceSecure -> "Set a screen lock on this watch and unlock it to use controls."
            !gate.dataTrusted -> "Controls are off until fresh vehicle data arrives."
            else -> null
        }

        return VehicleViewState(
            needsSetup = false,
            vehicleName = name,
            ringFraction = battery?.let { it / 100f },
            ringCharging = battery != null && gate.dataTrusted && snapshot.chargeState == ChargeState.CHARGING,
            // Like the charge itself it stays with old data: the status line says how far to trust both.
            ringLimitFraction = limit?.takeIf { battery != null && it < 100 }?.let { it / 100f },
            headline = headline,
            status = status,
            lastReadText = lastRead,
            lastReadWarning = readIsOld || data.readIssue != null,
            controls = controls,
            tileControls = controls.filter { it.id in TILE_ELIGIBLE }.take(TILE_CONTROL_SLOTS),
            details = snapshot?.let(::detailRows).orEmpty(),
            connectivity = snapshot?.let(::connectivity),
            tires = snapshot?.let(::tires),
            doors = snapshot?.let(::doors),
            controlsNote = controlsNote,
            staleAt = readAt?.takeIf { !readIsOld }?.plus(STALE_AFTER),
            contentDescription = buildString {
                append(name ?: "Rivian").append(". ")
                append(if (battery != null) "Battery $battery percent" else "Battery unknown")
                // Said at 100% too, where the ring has no mark for it.
                if (battery != null && limit != null) append(", charge limit $limit percent")
                if (range != null) append(", range $range")
                append(". ").append(status.spoken).append(". ")
                append(if (readAt != null) "Last read $lastRead." else "No data yet.")
            },
        )
    }

    /** Warnings outrank secondary data. Only the first matching line is shown. */
    private fun statusLine(
        data: VehicleData,
        command: CommandStatus,
        readAt: Instant?,
        readIsOld: Boolean,
        now: Instant,
        timeFormatter: ReadTimeFormatter,
    ): StatusLine {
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
        val warning = snapshot.chargeState == ChargeState.FAULT || snapshot.lockState == LockState.JAMMED
        // What goes with the lock state: the first of these that has something to say. A warning
        // keeps the line as it is without the first two, so that nothing hides what is wrong.
        val part = listOfNotNull(
            if (warning) null else openPart(snapshot),
            // Before charging, because climate runs for a short time and the ring still shows charging.
            if (warning) null else cabinPart(snapshot),
            chargingPart(snapshot, readAt, now, timeFormatter),
        ).firstOrNull()

        val text = listOfNotNull(lock, part?.text).joinToString(if (part?.ownLine == true) " • " else " · ").ifEmpty { "No status reported" }
        val spoken = part?.spoken?.let { listOfNotNull(lock, it).joinToString(". ") }
        return StatusLine(text, warning, spoken ?: text)
    }

    /** What the status line says beside the lock state. */
    private class StatusPart(
        val text: String,
        /** True when the lock state and this are too wide for one line of a round tile, so each gets its own. */
        val ownLine: Boolean,
        /** [text] in words, or null to read the line aloud as it is written. */
        val spoken: String? = null,
    )

    /** What is open, whether or not the vehicle is locked. Null when nothing is known to be: that is not "all closed". */
    private fun openPart(s: VehicleSnapshot): StatusPart? = openText(openings(s))?.let { StatusPart(it, ownLine = true, spoken = it) }

    /**
     * The measured cabin temperature and the target, only while climate is reported running,
     * whatever started it. Null without a unit, as in Details, although the unit itself is not said.
     */
    private fun cabinPart(s: VehicleSnapshot): StatusPart? {
        if (s.preconditioning != true || s.tempUnit == null) return null
        val cabin = s.cabinTemp ?: return null
        val target = s.targetTemp?.takeIf { it != cabin }
        // A minus sign is easily lost when read aloud.
        fun inWords(degrees: Int) = if (degrees < 0) "minus ${-degrees}" else "$degrees"
        return StatusPart(
            text = "Cabin $cabin°" + target?.let { " → $it°" }.orEmpty(),
            ownLine = true,
            spoken = "Cabin ${inWords(cabin)} ${if (cabin in -1..1 && cabin != 0) "degree" else "degrees"}" + target?.let { ", target ${inWords(it)}" }.orEmpty(),
        )
    }

    private fun chargingPart(s: VehicleSnapshot, readAt: Instant?, now: Instant, timeFormatter: ReadTimeFormatter): StatusPart? {
        val done = chargingDoneAt(s, readAt, now)?.let(timeFormatter::formatTime)
        val power = chargingPower(s, besideTime = done != null)
        val text = when (s.chargeState) {
            ChargeState.CHARGING -> when {
                power != null && done != null -> "$power · $done"
                done != null -> "Done $done"
                power != null -> "Charging $power"
                else -> "Charging"
            }
            ChargeState.PLUGGED_IDLE -> "Plugged in"
            ChargeState.COMPLETE -> "Charged"
            ChargeState.FAULT -> "Charge fault"
            ChargeState.UNPLUGGED, ChargeState.UNKNOWN, null -> return null
        }
        val speed = when (power) {
            null -> ""
            "1 kW" -> " at 1 kilowatt"
            else -> " at ${power.removeSuffix(" kW")} kilowatts"
        }
        return StatusPart(
            text = text,
            ownLine = power != null || done != null,
            spoken = done?.let { "Charging$speed, done at $it" },
        )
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

    /** The charge limit in percent, or null when it was not reported or cannot be one. */
    private fun chargeLimit(s: VehicleSnapshot): Int? = s.chargeLimitPct?.takeIf { it in 1..100 }

    /**
     * Charging power as text, only while charging and only when something is flowing. [besideTime]
     * drops the decimal from 10 kW up, where the tile needs the width for the finish time.
     */
    private fun chargingPower(s: VehicleSnapshot, besideTime: Boolean = false): String? =
        s.chargePowerKw?.takeIf { s.chargeState == ChargeState.CHARGING && it >= 0.05 }
            ?.let { formatPower(if (besideTime && it >= 10) Math.round(it).toDouble() else it) }

    /**
     * When the vehicle expects to finish charging: its own estimate, counted from the read that
     * brought it. Null once that has passed, and from a day ahead, where a time alone would mislead.
     */
    private fun chargingDoneAt(s: VehicleSnapshot, readAt: Instant?, now: Instant): Instant? {
        val minutes = s.chargeMinutesLeft?.takeIf { s.chargeState == ChargeState.CHARGING && it > 0 } ?: return null
        val done = readAt?.plus(Duration.ofMinutes(minutes.toLong())) ?: return null
        return done.takeIf { it > now && Duration.between(now, it) < Duration.ofDays(1) }
    }

    /** Only fields that were actually reported, each with an explicit unit. */
    private fun detailRows(s: VehicleSnapshot): List<DetailRow> = buildList {
        val unit = s.tempUnit?.label
        if (s.cabinTemp != null && unit != null) add(DetailRow("Cabin", "${s.cabinTemp}$unit"))
        if (s.targetTemp != null && unit != null) add(DetailRow("Climate target", "${s.targetTemp}$unit"))
        when (s.chargeState) {
            ChargeState.UNPLUGGED -> add(DetailRow("Charger", "Unplugged"))
            ChargeState.PLUGGED_IDLE -> add(DetailRow("Charger", "Plugged in, idle"))
            ChargeState.CHARGING -> add(DetailRow("Charger", "Charging"))
            ChargeState.COMPLETE -> add(DetailRow("Charger", "Charging complete"))
            ChargeState.FAULT -> add(DetailRow("Charger", "Fault"))
            ChargeState.UNKNOWN, null -> Unit
        }
        chargeLimit(s)?.let { add(DetailRow("Charge to", "$it%")) }
        chargingPower(s)?.let { add(DetailRow("Charging speed", it)) }
        if (s.chargeState == ChargeState.CHARGING) {
            s.chargeMinutesLeft?.takeIf { it > 0 }?.let { add(DetailRow("Time left", formatMinutes(it))) }
        }
        s.vehicleName?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Name", it)) }
        s.vehicleModel?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Model", it)) }
        s.softwareVersion?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Software", it)) }
    }

    /** Only what was reported. With nothing reported there is no connectivity to show at all. */
    private fun connectivity(s: VehicleSnapshot): ConnectivityUi? {
        // A network name, signal, band or speed left over from the last connection would read as current.
        val wifiLinked = s.wifiStatus == null || s.wifiStatus == WifiStatus.CONNECTED

        val wifi = buildList {
            s.wifiStatus?.let { add(DetailRow("Status", wifiStatusText(it))) }
            if (wifiLinked) {
                s.wifiSsid?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Network", it)) }
                signalText(s.wifiDbm, WIFI_SIGNAL)?.let { add(DetailRow("Signal", it)) }
                wifiBand(s.wifiMhz)?.let { add(DetailRow("Band", it)) }
                s.wifiMbps?.takeIf { it in 1..100_000 }?.let { add(DetailRow("Link speed", "$it Mbps")) }
            }
        }
        val cellular = buildList {
            s.cellCarrier?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Carrier", it)) }
            s.cellMode?.takeIf { it.isNotBlank() }?.let { add(DetailRow("Network type", it)) }
            signalText(s.cellDbm, CELLULAR_SIGNAL)?.let { add(DetailRow("Signal", it)) }
        }
        if (wifi.isEmpty() && cellular.isEmpty()) return null

        // The vehicle reports no cellular status, so cellular counts as in use whenever it reports any of it.
        val inUse = listOfNotNull(
            "Wi-Fi".takeIf { wifiLinked && wifi.isNotEmpty() },
            "Cellular".takeIf { cellular.isNotEmpty() },
        )
        return ConnectivityUi(inUse.joinToString(" · ").ifEmpty { "Not connected" }, wifi, cellular)
    }

    private fun wifiStatusText(status: WifiStatus): String = when (status) {
        WifiStatus.NOT_CONNECTED -> "Not connected"
        WifiStatus.CONNECTED -> "Connected"
        WifiStatus.SCANNING -> "Scanning"
        WifiStatus.CONNECTING -> "Connecting"
        WifiStatus.DISCONNECTING -> "Disconnecting"
        WifiStatus.CONNECTION_FAILED -> "Connection failed"
        WifiStatus.DISABLED -> "Off"
        WifiStatus.SCAN_FAILURE -> "Scan failed"
    }

    /** The weakest signal, in dBm, that still earns each word. Anything weaker is "Poor". */
    private class SignalZones(val excellent: Int, val good: Int, val fair: Int)

    // The zones in common use. Wi-Fi is judged on received signal strength. Cellular is judged
    // as LTE reference signal power, which reads about 20 dB lower for the same quality.
    private val WIFI_SIGNAL = SignalZones(excellent = -50, good = -60, fair = -70)
    private val CELLULAR_SIGNAL = SignalZones(excellent = -80, good = -90, fair = -100)

    /** "Good · -58 dBm". The number stays beside the word because the zones are a convention. */
    private fun signalText(dbm: Int?, zones: SignalZones): String? {
        if (dbm == null || dbm !in -150..-1) return null
        val quality = when {
            dbm >= zones.excellent -> "Excellent"
            dbm >= zones.good -> "Good"
            dbm >= zones.fair -> "Fair"
            else -> "Poor"
        }
        return "$quality · $dbm dBm"
    }

    /** The band a channel frequency belongs to. A frequency in no Wi-Fi band is not shown. */
    private fun wifiBand(mhz: Int?): String? = when (mhz) {
        null -> null
        in 2400..2500 -> "2.4 GHz"
        in 4900..5924 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        else -> null
    }

    private fun bodyShape(s: VehicleSnapshot): BodyShape = if (s.rearKind == RearKind.TAILGATE) BodyShape.PICKUP else BodyShape.SUV

    /** All four tires, or null when nothing at all is reported about any of them. */
    private fun tires(s: VehicleSnapshot): TiresUi? {
        val unit = s.tireUnit
        // A figure without its unit says nothing.
        val pressures = if (unit == null) emptyMap() else s.tirePressures.filterValues(unit::holds)
        val statuses = s.tireStatuses
        if (pressures.isEmpty() && statuses.isEmpty()) return null

        val tires = TirePosition.entries.map { position ->
            val figure = unit?.let { u -> pressures[position]?.let { formatPressure(it, u) } }
            val warning = statuses[position]?.let(::tireWarningText)
            TireUi(
                position = position,
                figure = figure ?: "—",
                statusText = warning,
                warning = warning != null,
                spoken = listOfNotNull(
                    tirePositionText(position),
                    if (figure != null) "$figure ${unit.label}" else "pressure not reported",
                    warning?.lowercase(Locale.US),
                ).joinToString(", "),
            )
        }

        val warned = tires.filter { it.warning }
        val summary = when {
            warned.size == 1 -> "${tirePositionText(warned.single().position)} · ${warned.single().statusText}"
            warned.isNotEmpty() -> "${tireWarningText(statuses.values.max())} · ${warned.size} tires"
            TirePosition.entries.all { it in pressures && statuses[it] == TireStatus.OK } -> "All OK"
            else -> "Some readings missing"
        }
        return TiresUi(
            title = if (unit != null && pressures.isNotEmpty()) "Tires · ${unit.label}" else "Tires",
            summary = summary,
            warning = warned.isNotEmpty(),
            body = bodyShape(s),
            tires = tires,
        )
    }

    /** Never "Low": the Rivian integration does not say which way a pressure is off. */
    private fun tireWarningText(status: TireStatus): String? = when (status) {
        TireStatus.OK -> null
        TireStatus.WARNING_SOFT -> "Check"
        TireStatus.WARNING_HARD -> "Check now"
        TireStatus.WARNING_PUNCTURE -> "Puncture"
    }

    private fun tirePositionText(position: TirePosition): String = when (position) {
        TirePosition.FRONT_LEFT -> "Front left"
        TirePosition.FRONT_RIGHT -> "Front right"
        TirePosition.REAR_LEFT -> "Rear left"
        TirePosition.REAR_RIGHT -> "Rear right"
    }

    /** "36", "248" or "2.5": a tenth of a bar is about 1.5 psi, so only bar needs a decimal. */
    private fun formatPressure(pressure: Double, unit: PressureUnit): String = when (unit) {
        PressureUnit.PSI, PressureUnit.KPA -> "${Math.round(pressure)}"
        PressureUnit.BAR -> Math.round(pressure * 10).let { "${it / 10}.${it % 10}" }
    }

    /** Everything that opens, or null when none of the four doors is reported, as from an older package. */
    private fun doors(s: VehicleSnapshot): DoorsUi? {
        val all = openings(s)
        if (all.none { (_, it) -> it.opening.isDoor && it.reported }) return null
        val summary = openText(all) ?: when {
            // "All closed" vouches for every one of them, so each must have been reported closed.
            all.any { (_, it) -> !it.reported } -> "Some not reported"
            else -> "All closed"
        }
        return DoorsUi(summary, bodyShape(s), all.map { (_, it) -> it })
    }

    /** The four doors, the frunk, and the rear if the vehicle has one, each with its name, in [Opening] order. */
    private fun openings(s: VehicleSnapshot): List<Pair<String, OpeningUi>> = buildList {
        add(opening(Opening.FRONT_LEFT_DOOR, "Front left", s.doors[DoorPosition.FRONT_LEFT]))
        add(opening(Opening.FRONT_RIGHT_DOOR, "Front right", s.doors[DoorPosition.FRONT_RIGHT]))
        add(opening(Opening.REAR_LEFT_DOOR, "Rear left", s.doors[DoorPosition.REAR_LEFT]))
        add(opening(Opening.REAR_RIGHT_DOOR, "Rear right", s.doors[DoorPosition.REAR_RIGHT]))
        add(opening(Opening.FRUNK, "Frunk", s.frunkState))
        when (s.rearKind) {
            RearKind.LIFTGATE -> add(opening(Opening.REAR, "Liftgate", s.rearState))
            RearKind.TAILGATE -> add(opening(Opening.REAR, "Tailgate", s.rearState))
            RearKind.NONE -> Unit
        }
    }

    /** "Frunk open", "Liftgate opening", or "2 open" for several. Null when none of [openings] is known to be open. */
    private fun openText(openings: List<Pair<String, OpeningUi>>): String? {
        val open = openings.filter { (_, it) -> it.open }
        return when (open.size) {
            0 -> null
            1 -> open.single().let { (name, it) -> "$name ${stateWord(it.text)}" }
            else -> "${open.size} open"
        }
    }

    private val Opening.isDoor: Boolean get() = this != Opening.FRUNK && this != Opening.REAR

    /** [name] with what to draw for it. A door is only ever open or closed; the frunk and rear can also be moving. */
    private fun opening(opening: Opening, name: String, state: ClosureState?): Pair<String, OpeningUi> {
        val text = when (state) {
            ClosureState.OPEN -> "Open"
            ClosureState.CLOSED -> "Closed"
            ClosureState.OPENING -> "Opening…"
            ClosureState.CLOSING -> "Closing…"
            ClosureState.UNKNOWN, ClosureState.UNAVAILABLE, null -> null
        }
        return name to OpeningUi(
            opening = opening,
            caption = if (opening.isDoor) null else name,
            text = text ?: "—",
            reported = text != null,
            open = text != null && state != ClosureState.CLOSED,
            spoken = (if (opening.isDoor) "$name door" else name) + ", " + (text?.let(::stateWord) ?: "not reported"),
        )
    }

    /** "Opening…" within a phrase. */
    private fun stateWord(text: String): String = text.removeSuffix("…").lowercase(Locale.US)

    private fun formatMinutes(minutes: Int): String =
        if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}
