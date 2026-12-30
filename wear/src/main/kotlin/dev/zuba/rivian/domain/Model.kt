package dev.zuba.rivian.domain

import java.time.Instant

/** Highest snapshot schema this build understands. A newer schema blocks controls. */
const val SUPPORTED_SCHEMA_VERSION = 1

enum class LockState { LOCKED, UNLOCKED, LOCKING, UNLOCKING, JAMMED, UNKNOWN }

enum class ClosureState { OPEN, CLOSED, OPENING, CLOSING, UNKNOWN, UNAVAILABLE }

enum class ChargeState { UNPLUGGED, PLUGGED_IDLE, CHARGING, COMPLETE, FAULT, UNKNOWN }

enum class RearKind { LIFTGATE, TAILGATE, NONE }

/** A heated seat's setting as the vehicle reports it. */
enum class HeatLevel { OFF, LOW, MEDIUM, HIGH }

/**
 * The vehicle's Wi-Fi link as it last reported it. The wire names are the Rivian
 * integration's own; anything else is "not reported".
 */
enum class WifiStatus(val wire: String) {
    NOT_CONNECTED("not_connected"),
    CONNECTED("connected"),
    SCANNING("scanning"),
    CONNECTING("connecting"),
    DISCONNECTING("disconnecting"),
    CONNECTION_FAILED("connection_failed"),
    DISABLED("disabled"),
    SCAN_FAILURE("scan_failure");

    companion object {
        fun fromWire(wire: String): WifiStatus? = entries.firstOrNull { it.wire == wire }
    }
}

/** The four tires, in the order they are listed. The wire names are part of the snapshot's field names. */
enum class TirePosition(val wire: String) {
    FRONT_LEFT("front_left"),
    FRONT_RIGHT("front_right"),
    REAR_LEFT("rear_left"),
    REAR_RIGHT("rear_right"),
}

/** The four doors, in the order they are listed. The wire names are part of the snapshot's field names. */
enum class DoorPosition(val wire: String) {
    FRONT_LEFT("front_left"),
    FRONT_RIGHT("front_right"),
    REAR_LEFT("rear_left"),
    REAR_RIGHT("rear_right"),
}

/** The unit Home Assistant shows tire pressure in, with the highest figure that is a reading: 6 bar. */
enum class PressureUnit(val label: String, private val max: Double) {
    PSI("psi", 87.1),
    BAR("bar", 6.0),
    KPA("kPa", 600.0);

    /** The vehicle sends an impossible pressure when it has none. Zero is possible: it can be a flat tire. */
    fun holds(pressure: Double): Boolean = pressure in 0.0..max

    companion object {
        fun fromWire(wire: String): PressureUnit? = entries.firstOrNull { it.label == wire }
    }
}

/**
 * The vehicle's own verdict on one tire. The wire names are the Rivian integration's; anything
 * else is "not reported". In order of urgency, the most urgent last.
 */
enum class TireStatus(val wire: String) {
    OK("ok"),
    WARNING_SOFT("warning_soft"),
    WARNING_HARD("warning_hard"),
    WARNING_PUNCTURE("warning_puncture");

    companion object {
        fun fromWire(wire: String): TireStatus? = entries.firstOrNull { it.wire == wire }
    }
}

/** Update health reported by the Home Assistant snapshot sensor, not by this app. */
enum class VehicleHealth { OK, STALE, UNKNOWN }

enum class DistanceUnit(val label: String) { MILES("mi"), KILOMETERS("km") }

enum class TempUnit(val label: String) { FAHRENHEIT("°F"), CELSIUS("°C") }

/**
 * The complete, fixed list of commands this app can ever request. Anything else in
 * Home Assistant data is ignored. There is deliberately no frunk-close and no
 * tailgate-close entry.
 */
enum class VehicleAction(val wire: String) {
    CLIMATE_START("climate_start"),
    CLIMATE_STOP("climate_stop"),
    LOCK("lock"),
    UNLOCK("unlock"),
    LIFTGATE_OPEN("liftgate_open"),
    LIFTGATE_CLOSE("liftgate_close"),
    TAILGATE_DROP("tailgate_drop"),
    FRUNK_OPEN("frunk_open"),
    STEERING_HEAT_ON("steering_heat_on"),
    STEERING_HEAT_OFF("steering_heat_off"),
    DRIVER_SEAT_HEAT_ON("driver_seat_heat_on"),
    DRIVER_SEAT_HEAT_OFF("driver_seat_heat_off"),
    ALARM_ON("alarm_on"),
    ALARM_OFF("alarm_off");

    companion object {
        /** Unknown strings (including "frunk_close") map to null and grant nothing. */
        fun fromWire(wire: String): VehicleAction? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * One vehicle's normalized state as read from `sensor.rivian_watch_snapshot`.
 * Null always means "not reported"; it is never coerced to zero, unlocked or stopped.
 */
data class VehicleSnapshot(
    val schemaVersion: Int = SUPPORTED_SCHEMA_VERSION,
    val health: VehicleHealth = VehicleHealth.OK,
    val vehicleModel: String? = null,
    /** What the owner calls the vehicle, as Home Assistant has it. Shown on the watch only; never logged. */
    val vehicleName: String? = null,
    val rearKind: RearKind = RearKind.NONE,
    val supportedActions: Set<VehicleAction> = emptySet(),
    val allowedActions: Set<VehicleAction> = emptySet(),
    val batteryPct: Int? = null,
    val rangeValue: Int? = null,
    val rangeUnit: DistanceUnit? = null,
    val lockState: LockState? = null,
    val rearState: ClosureState? = null,
    val frunkState: ClosureState? = null,
    val chargeState: ChargeState? = null,
    val chargeLimitPct: Int? = null,
    val chargeMinutesLeft: Int? = null,
    /** Power going into the battery right now, in kW. Only reported while charging. */
    val chargePowerKw: Double? = null,
    val cabinTemp: Int? = null,
    val targetTemp: Int? = null,
    val tempUnit: TempUnit? = null,
    val preconditioning: Boolean? = null,
    val steeringHeat: Boolean? = null,
    val driverSeatHeat: HeatLevel? = null,
    val alarmSounding: Boolean? = null,
    val softwareVersion: String? = null,
    // Connectivity: what the vehicle last told Rivian about its own links. All optional; a
    // package without these fields simply has no Connectivity screen.
    val wifiStatus: WifiStatus? = null,
    /** The Wi-Fi network's name. Shown on the watch only; never logged. */
    val wifiSsid: String? = null,
    val wifiDbm: Int? = null,
    /** The channel's frequency. Only its band (2.4, 5 or 6 GHz) is shown. */
    val wifiMhz: Int? = null,
    /** Link speed in Mbit/s. */
    val wifiMbps: Int? = null,
    val cellCarrier: String? = null,
    /** The cellular network type as the vehicle names it, e.g. "LTE". */
    val cellMode: String? = null,
    val cellDbm: Int? = null,
    // Tires, as the vehicle last reported them. All optional. A tire missing from a map was not
    // reported; it is never taken as zero or as OK.
    val tireUnit: PressureUnit? = null,
    val tirePressures: Map<TirePosition, Double> = emptyMap(),
    val tireStatuses: Map<TirePosition, TireStatus> = emptyMap(),
    /** Open or closed, as the vehicle last reported it. A door missing here was not reported; it is never taken as closed. */
    val doors: Map<DoorPosition, ClosureState> = emptyMap(),
) {
    val schemaSupported: Boolean get() = schemaVersion == SUPPORTED_SCHEMA_VERSION
}

enum class SetupState { NOT_CONFIGURED, CONFIGURED }

/** Why the most recent read attempt failed. Null on [VehicleData] means it succeeded. */
enum class ReadIssue {
    OFFLINE,
    AUTH_EXPIRED,
    /** Something in front of Home Assistant (a proxy or access policy) answered instead of it. */
    PROXY_AUTH,
    MISSING_PACKAGE,
    RATE_LIMITED,
    /** Home Assistant answered, but not with a snapshot this app can read. */
    BAD_RESPONSE,
}

/** Everything the cache holds: last good snapshot plus how the last read went. */
data class VehicleData(
    val setup: SetupState = SetupState.NOT_CONFIGURED,
    val snapshot: VehicleSnapshot? = null,
    /** Time of the last successful Home Assistant read. Not a vehicle sample time. */
    val lastReadAt: Instant? = null,
    val readIssue: ReadIssue? = null,
)

/** Result of asking Home Assistant to run one command. Accepted is a request, not proof. */
sealed interface SendResult {
    data object Accepted : SendResult
    data class Rejected(val reason: String) : SendResult
    data object Offline : SendResult
    /** The request may or may not have reached Home Assistant. Reconcile by reading only. */
    data object Ambiguous : SendResult
}

/** Lifecycle of the single in-flight user decision. Never a queue. */
sealed interface CommandStatus {
    data object Idle : CommandStatus
    data class Pending(val action: VehicleAction, val dispatchedAt: Instant) : CommandStatus
    data class Observed(val action: VehicleAction) : CommandStatus
    data class NotConfirmed(val action: VehicleAction) : CommandStatus
    data class Rejected(val action: VehicleAction, val reason: String) : CommandStatus
    data class Offline(val action: VehicleAction) : CommandStatus
}

/** Names are stored in tap tokens and navigation hints: add at the end, never rename. */
enum class ControlId { CLIMATE, LOCK, REAR, FRUNK, STEERING_HEAT, SEAT_HEAT, ALARM }
