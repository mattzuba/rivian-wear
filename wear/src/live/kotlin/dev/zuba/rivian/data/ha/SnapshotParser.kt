package dev.zuba.rivian.data.ha

import dev.zuba.rivian.domain.ChargeState
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.DistanceUnit
import dev.zuba.rivian.domain.DoorPosition
import dev.zuba.rivian.domain.HeatLevel
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.PressureUnit
import dev.zuba.rivian.domain.RearKind
import dev.zuba.rivian.domain.TempUnit
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.TireStatus
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleHealth
import dev.zuba.rivian.domain.VehicleSnapshot
import dev.zuba.rivian.domain.WifiStatus
import dev.zuba.rivian.domain.takeWhole
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads the JSON that Home Assistant returns for `sensor.rivian_watch_snapshot`.
 *
 * The rule throughout: a value is either exactly what the app expects, or it is "not
 * reported". Nothing unexpected is ever turned into zero, unlocked, stopped, or an action.
 * Unknown fields are ignored.
 */
object SnapshotParser {

    private val REAR_ACTIONS = setOf(VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE, VehicleAction.TAILGATE_DROP)
    private val LIFTGATE_ACTIONS = setOf(VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE)

    /** A Wi-Fi network name is at most 32 bytes. */
    private const val MAX_SSID = 32
    private const val MAX_NAME = 24
    private const val MAX_VEHICLE_NAME = 32

    /** Control characters and line breaks, which no single line of text can show. */
    private val UNPRINTABLE = Regex("[\\p{Cc}\\u2028\\u2029]+")

    /** Returns null if [body] is not a Home Assistant entity state object at all. */
    fun parse(body: String): VehicleSnapshot? {
        val root = try {
            JSONObject(body)
        } catch (_: JSONException) {
            return null
        }
        if (!root.has("state")) return null
        val attrs = root.optJSONObject("attributes") ?: JSONObject()

        val health = when (root.opt("state")) {
            "ok" -> VehicleHealth.OK
            "stale" -> VehicleHealth.STALE
            // Includes Home Assistant's own "unknown" and "unavailable".
            else -> VehicleHealth.UNKNOWN
        }

        val rearKind = when (attrs.text("rear_kind")) {
            "liftgate" -> RearKind.LIFTGATE
            "tailgate" -> RearKind.TAILGATE
            else -> RearKind.NONE
        }
        val supported = rearConsistent(attrs.actions("supported_actions"), rearKind)
        // An action can only be allowed now if it is supported at all.
        val allowed = attrs.actions("allowed_actions") intersect supported

        val rangeUnit = when (attrs.text("range_unit")) {
            "mi" -> DistanceUnit.MILES
            "km" -> DistanceUnit.KILOMETERS
            else -> null
        }
        val tempUnit = when (attrs.text("temp_unit")) {
            "°F", "F" -> TempUnit.FAHRENHEIT
            "°C", "C" -> TempUnit.CELSIUS
            else -> null
        }
        val tireUnit = attrs.text("tire_unit")?.let(PressureUnit::fromWire)

        return VehicleSnapshot(
            // A missing or malformed version is not version 1: it blocks controls.
            schemaVersion = attrs.wholeNumber("schema_version") ?: 0,
            health = health,
            vehicleModel = attrs.text("vehicle_model")?.take(24),
            vehicleName = attrs.vehicleName(),
            rearKind = rearKind,
            supportedActions = supported,
            allowedActions = allowed,
            batteryPct = attrs.number("battery_pct")?.takeIf { it in 0.0..100.0 }?.roundToInt(),
            rangeValue = attrs.number("range_value")?.takeIf { it in 0.0..2000.0 }?.roundToInt(),
            rangeUnit = rangeUnit,
            lockState = attrs.text("lock_state")?.let(::lockState),
            rearState = if (rearKind == RearKind.NONE) null else attrs.text("rear_state")?.let(::closureState),
            frunkState = attrs.text("frunk_state")?.let(::closureState),
            chargeState = attrs.text("charge_state")?.let(::chargeState),
            chargeLimitPct = attrs.number("charge_limit_pct")?.takeIf { it in 0.0..100.0 }?.roundToInt(),
            chargeMinutesLeft = attrs.number("charge_minutes_left")?.takeIf { it in 0.0..10_080.0 }?.roundToInt(),
            chargePowerKw = attrs.number("charge_power_kw")?.takeIf { it in 0.0..1000.0 },
            cabinTemp = if (tempUnit == null) null else attrs.number("cabin_temp")?.takeIf { it in -80.0..200.0 }?.roundToInt(),
            targetTemp = if (tempUnit == null) null else attrs.number("target_temp")?.takeIf { it in -80.0..200.0 }?.roundToInt(),
            tempUnit = tempUnit,
            preconditioning = attrs.opt("preconditioning") as? Boolean,
            steeringHeat = attrs.opt("steering_heat") as? Boolean,
            driverSeatHeat = attrs.text("driver_seat_heat")?.let(::heatLevel),
            alarmSounding = attrs.opt("alarm_sounding") as? Boolean,
            softwareVersion = attrs.text("software_version")?.take(24),
            wifiStatus = attrs.text("wifi_status")?.let(WifiStatus::fromWire),
            wifiSsid = attrs.name("wifi_ssid")?.take(MAX_SSID),
            wifiDbm = attrs.dbm("wifi_dbm"),
            wifiMhz = attrs.wholeNumber("wifi_mhz")?.takeIf { it in 1_000..8_000 },
            wifiMbps = attrs.wholeNumber("wifi_mbps")?.takeIf { it in 1..100_000 },
            cellCarrier = attrs.name("cell_carrier")?.take(MAX_NAME),
            cellMode = attrs.name("cell_mode")?.take(MAX_NAME),
            cellDbm = attrs.dbm("cell_dbm"),
            tireUnit = tireUnit,
            // A figure without its unit could be anything, so it is not a reading.
            tirePressures = if (tireUnit == null) emptyMap() else reportedTires { attrs.number(pressureKey(it))?.takeIf(tireUnit::holds) },
            tireStatuses = reportedTires { position -> attrs.text(statusKey(position))?.let(TireStatus::fromWire) },
            doors = buildMap {
                for (position in DoorPosition.entries) attrs.text(doorKey(position))?.let(::doorState)?.let { put(position, it) }
            },
        )
    }

    /**
     * Writes a snapshot back in the same wire format, for the on-watch cache. Reading the
     * cache goes through [parse] again, so cached data gets exactly the same checks.
     */
    fun encode(snapshot: VehicleSnapshot): String {
        val attrs = JSONObject()
        attrs.put("schema_version", snapshot.schemaVersion)
        snapshot.vehicleModel?.let { attrs.put("vehicle_model", it) }
        snapshot.vehicleName?.let { attrs.put("vehicle_name", it) }
        attrs.put("rear_kind", snapshot.rearKind.name.lowercase())
        attrs.put("supported_actions", JSONArray(snapshot.supportedActions.map { it.wire }))
        attrs.put("allowed_actions", JSONArray(snapshot.allowedActions.map { it.wire }))
        snapshot.batteryPct?.let { attrs.put("battery_pct", it) }
        snapshot.rangeValue?.let { attrs.put("range_value", it) }
        snapshot.rangeUnit?.let { attrs.put("range_unit", it.label) }
        snapshot.lockState?.let { attrs.put("lock_state", it.name.lowercase()) }
        snapshot.rearState?.let { attrs.put("rear_state", it.name.lowercase()) }
        snapshot.frunkState?.let { attrs.put("frunk_state", it.name.lowercase()) }
        snapshot.chargeState?.let { attrs.put("charge_state", it.name.lowercase()) }
        snapshot.chargeLimitPct?.let { attrs.put("charge_limit_pct", it) }
        snapshot.chargeMinutesLeft?.let { attrs.put("charge_minutes_left", it) }
        snapshot.cabinTemp?.let { attrs.put("cabin_temp", it) }
        snapshot.targetTemp?.let { attrs.put("target_temp", it) }
        snapshot.tempUnit?.let { attrs.put("temp_unit", it.label) }
        snapshot.preconditioning?.let { attrs.put("preconditioning", it) }
        snapshot.chargePowerKw?.let { attrs.put("charge_power_kw", it) }
        snapshot.steeringHeat?.let { attrs.put("steering_heat", it) }
        snapshot.driverSeatHeat?.let { attrs.put("driver_seat_heat", it.name.lowercase()) }
        snapshot.alarmSounding?.let { attrs.put("alarm_sounding", it) }
        snapshot.softwareVersion?.let { attrs.put("software_version", it) }
        snapshot.wifiStatus?.let { attrs.put("wifi_status", it.wire) }
        snapshot.wifiSsid?.let { attrs.put("wifi_ssid", it) }
        snapshot.wifiDbm?.let { attrs.put("wifi_dbm", it) }
        snapshot.wifiMhz?.let { attrs.put("wifi_mhz", it) }
        snapshot.wifiMbps?.let { attrs.put("wifi_mbps", it) }
        snapshot.cellCarrier?.let { attrs.put("cell_carrier", it) }
        snapshot.cellMode?.let { attrs.put("cell_mode", it) }
        snapshot.cellDbm?.let { attrs.put("cell_dbm", it) }
        snapshot.tireUnit?.let { attrs.put("tire_unit", it.label) }
        snapshot.tirePressures.forEach { (position, pressure) -> attrs.put(pressureKey(position), pressure) }
        snapshot.tireStatuses.forEach { (position, status) -> attrs.put(statusKey(position), status.wire) }
        snapshot.doors.forEach { (position, state) -> attrs.put(doorKey(position), state.name.lowercase()) }
        return JSONObject()
            .put("state", snapshot.health.name.lowercase())
            .put("attributes", attrs)
            .toString()
    }

    /**
     * Rear actions must match the mapped mechanism. A liftgate never gets a tailgate action
     * or the reverse, and a package that claims both kinds is treated as having neither.
     */
    private fun rearConsistent(actions: Set<VehicleAction>, rearKind: RearKind): Set<VehicleAction> {
        val claimsLiftgate = actions.any { it in LIFTGATE_ACTIONS }
        val claimsTailgate = VehicleAction.TAILGATE_DROP in actions
        if (claimsLiftgate && claimsTailgate) return actions - REAR_ACTIONS
        return when (rearKind) {
            RearKind.LIFTGATE -> actions - VehicleAction.TAILGATE_DROP
            RearKind.TAILGATE -> actions - LIFTGATE_ACTIONS
            RearKind.NONE -> actions - REAR_ACTIONS
        }
    }

    private fun lockState(value: String): LockState = when (value) {
        "locked" -> LockState.LOCKED
        "unlocked" -> LockState.UNLOCKED
        "locking" -> LockState.LOCKING
        "unlocking" -> LockState.UNLOCKING
        "jammed" -> LockState.JAMMED
        else -> LockState.UNKNOWN
    }

    private fun closureState(value: String): ClosureState = when (value) {
        "open" -> ClosureState.OPEN
        "closed" -> ClosureState.CLOSED
        "opening" -> ClosureState.OPENING
        "closing" -> ClosureState.CLOSING
        "unavailable" -> ClosureState.UNAVAILABLE
        else -> ClosureState.UNKNOWN
    }

    /** A door is open or closed. Any other word is "not reported", so it can never be mistaken for closed. */
    private fun doorState(value: String): ClosureState? = when (value) {
        "open" -> ClosureState.OPEN
        "closed" -> ClosureState.CLOSED
        else -> null
    }

    private fun chargeState(value: String): ChargeState = when (value) {
        "unplugged" -> ChargeState.UNPLUGGED
        "plugged_idle" -> ChargeState.PLUGGED_IDLE
        "charging" -> ChargeState.CHARGING
        "complete" -> ChargeState.COMPLETE
        "fault" -> ChargeState.FAULT
        else -> ChargeState.UNKNOWN
    }

    /** An unrecognized level is "not reported", so it can never be mistaken for off. */
    private fun heatLevel(value: String): HeatLevel? = when (value) {
        "off" -> HeatLevel.OFF
        "low" -> HeatLevel.LOW
        "medium" -> HeatLevel.MEDIUM
        "high" -> HeatLevel.HIGH
        else -> null
    }

    private fun doorKey(position: DoorPosition) = "door_${position.wire}"
    private fun pressureKey(position: TirePosition) = "tire_${position.wire}"
    private fun statusKey(position: TirePosition) = "tire_${position.wire}_status"

    /** The tires [read] finds something for. The others are left out: not reported. */
    private fun <T : Any> reportedTires(read: (TirePosition) -> T?): Map<TirePosition, T> = buildMap {
        for (position in TirePosition.entries) read(position)?.let { put(position, it) }
    }

    /** A string attribute, or null for anything else (including JSON null and empty text). */
    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * A finite number, or null. Home Assistant sometimes renders a template number as text,
     * so "76" counts; "unknown", "" and anything else do not.
     */
    private fun JSONObject.number(key: String): Double? = when (val value = opt(key)) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    private fun JSONObject.wholeNumber(key: String): Int? =
        number(key)?.takeIf { it == Math.floor(it) && it in 0.0..1_000_000.0 }?.toInt()

    /**
     * A name someone chose, such as a Wi-Fi network or the vehicle. Home Assistant renders a template
     * result made only of digits as a number, so a network called "5551234" arrives as one.
     */
    private fun JSONObject.name(key: String): String? = when (val value = opt(key)) {
        is String -> value.trim().takeIf { it.isNotEmpty() }
        is Int, is Long -> value.toString()
        else -> null
    }

    /** One printable line, or null. The cap is this app's own, whatever the package sends. */
    private fun JSONObject.vehicleName(): String? =
        name("vehicle_name")?.replace(UNPRINTABLE, " ")?.trim()?.takeWhole(MAX_VEHICLE_NAME)?.trim()?.takeIf { it.isNotEmpty() }

    /** Signal strength in dBm: a negative number within what a radio can report. */
    private fun JSONObject.dbm(key: String): Int? = number(key)?.takeIf { it in -150.0..-1.0 }?.roundToInt()

    /** Known action names from a JSON list. Anything else, including "frunk_close", is dropped. */
    private fun JSONObject.actions(key: String): Set<VehicleAction> {
        val array = optJSONArray(key) ?: return emptySet()
        return buildSet {
            for (i in 0 until array.length()) {
                (array.opt(i) as? String)?.let(VehicleAction::fromWire)?.let(::add)
            }
        }
    }
}
