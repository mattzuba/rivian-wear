package dev.zuba.rivian.demo

import dev.zuba.rivian.domain.ChargeState
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.DistanceUnit
import dev.zuba.rivian.domain.DoorPosition
import dev.zuba.rivian.domain.HeatLevel
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.PressureUnit
import dev.zuba.rivian.domain.ReadIssue
import dev.zuba.rivian.domain.RearKind
import dev.zuba.rivian.domain.TempUnit
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.TireStatus
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleAction.ALARM_OFF
import dev.zuba.rivian.domain.VehicleAction.ALARM_ON
import dev.zuba.rivian.domain.VehicleAction.CLIMATE_START
import dev.zuba.rivian.domain.VehicleAction.CLIMATE_STOP
import dev.zuba.rivian.domain.VehicleAction.DRIVER_SEAT_HEAT_OFF
import dev.zuba.rivian.domain.VehicleAction.DRIVER_SEAT_HEAT_ON
import dev.zuba.rivian.domain.VehicleAction.FRUNK_OPEN
import dev.zuba.rivian.domain.VehicleAction.LIFTGATE_CLOSE
import dev.zuba.rivian.domain.VehicleAction.LIFTGATE_OPEN
import dev.zuba.rivian.domain.VehicleAction.LOCK
import dev.zuba.rivian.domain.VehicleAction.STEERING_HEAT_OFF
import dev.zuba.rivian.domain.VehicleAction.STEERING_HEAT_ON
import dev.zuba.rivian.domain.VehicleAction.TAILGATE_DROP
import dev.zuba.rivian.domain.VehicleAction.UNLOCK
import dev.zuba.rivian.domain.VehicleHealth
import dev.zuba.rivian.domain.VehicleSnapshot
import dev.zuba.rivian.domain.WifiStatus
import java.time.Duration

/**
 * One deterministic, entirely fictional situation. Nothing here is a real reading, a real
 * vehicle or a hardware test result.
 */
data class DemoScenario(
    val id: String,
    val group: String,
    val title: String,
    val configured: Boolean = true,
    /** State before any demo command. `allowedActions` is filled in by [DemoGuards]. */
    val snapshot: VehicleSnapshot? = null,
    /** How old the last successful read already is when the scenario is selected. */
    val readAge: Duration = Duration.ZERO,
    /** If set, every read fails this way and the cached values stay as they were. */
    val readIssue: ReadIssue? = null,
    /** False simulates Home Assistant accepting a call that the vehicle never acts on. */
    val commandsTakeEffect: Boolean = true,
    /** Supported actions that a Home Assistant guard is currently refusing, e.g. a protected climate mode. */
    val blockedActions: Set<VehicleAction> = emptySet(),
)

object DemoScenarios {
    const val DEFAULT_ID = "r2_parked_hot"
    const val NOT_CONFIGURED_ID = "not_configured"

    private val COMFORT_ACTIONS = setOf(
        STEERING_HEAT_ON, STEERING_HEAT_OFF, DRIVER_SEAT_HEAT_ON, DRIVER_SEAT_HEAT_OFF, ALARM_ON, ALARM_OFF,
    )
    private val R2_ACTIONS =
        setOf(CLIMATE_START, CLIMATE_STOP, LOCK, UNLOCK, LIFTGATE_OPEN, LIFTGATE_CLOSE, FRUNK_OPEN) + COMFORT_ACTIONS
    private val R1S_ACTIONS = R2_ACTIONS
    private val R1T_ACTIONS = setOf(CLIMATE_START, CLIMATE_STOP, LOCK, UNLOCK, TAILGATE_DROP, FRUNK_OPEN) + COMFORT_ACTIONS

    private fun tirePressures(frontLeft: Double, frontRight: Double, rearLeft: Double, rearRight: Double) = mapOf(
        TirePosition.FRONT_LEFT to frontLeft, TirePosition.FRONT_RIGHT to frontRight,
        TirePosition.REAR_LEFT to rearLeft, TirePosition.REAR_RIGHT to rearRight,
    )

    private val r2 = VehicleSnapshot(
        vehicleModel = "R2",
        vehicleName = "Juniper",
        rearKind = RearKind.LIFTGATE,
        supportedActions = R2_ACTIONS,
        batteryPct = 76,
        rangeValue = 218,
        rangeUnit = DistanceUnit.MILES,
        lockState = LockState.LOCKED,
        rearState = ClosureState.CLOSED,
        frunkState = ClosureState.CLOSED,
        chargeState = ChargeState.UNPLUGGED,
        chargeLimitPct = 80,
        cabinTemp = 104,
        targetTemp = 72,
        tempUnit = TempUnit.FAHRENHEIT,
        preconditioning = false,
        steeringHeat = false,
        driverSeatHeat = HeatLevel.OFF,
        alarmSounding = false,
        softwareVersion = "2026.46.0",
        wifiStatus = WifiStatus.CONNECTED,
        wifiSsid = "Garage",
        wifiDbm = -58,
        wifiMhz = 5200,
        wifiMbps = 433,
        cellCarrier = "Demo Mobile",
        cellMode = "LTE",
        cellDbm = -97,
        tireUnit = PressureUnit.PSI,
        tirePressures = tirePressures(42.3, 42.0, 43.1, 42.8),
        tireStatuses = TirePosition.entries.associateWith { TireStatus.OK },
        doors = DoorPosition.entries.associateWith { ClosureState.CLOSED },
    )
    private val r1s = r2.copy(vehicleModel = "R1S", vehicleName = "Basecamp", supportedActions = R1S_ACTIONS, batteryPct = 68, rangeValue = 241, cabinTemp = 78)
    private val r1t = r2.copy(
        vehicleModel = "R1T",
        vehicleName = "Pack Mule",
        rearKind = RearKind.TAILGATE,
        supportedActions = R1T_ACTIONS,
        batteryPct = 71,
        rangeValue = 233,
        cabinTemp = 78,
    )

    private fun battery(pct: Int?, range: Int?, limit: Int = 80, charge: ChargeState = ChargeState.UNPLUGGED) =
        r2.copy(batteryPct = pct, rangeValue = range, chargeLimitPct = limit, chargeState = charge, cabinTemp = 74)

    val all: List<DemoScenario> = listOf(
        // Everyday
        DemoScenario(DEFAULT_ID, "Everyday", "R2 parked and hot", snapshot = r2),
        DemoScenario(
            "r2_charging", "Everyday", "R2 charging",
            snapshot = r2.copy(batteryPct = 62, rangeValue = 178, chargeState = ChargeState.CHARGING, chargeMinutesLeft = 42, chargePowerKw = 11.5, cabinTemp = 71),
        ),
        DemoScenario(
            "r2_plugged_idle", "Everyday", "R2 plugged in, idle",
            snapshot = r2.copy(batteryPct = 55, rangeValue = 158, chargeState = ChargeState.PLUGGED_IDLE, cabinTemp = 68),
        ),
        DemoScenario("r2_unlocked", "Everyday", "R2 unlocked", snapshot = r2.copy(lockState = LockState.UNLOCKED, cabinTemp = 75)),
        DemoScenario("r2_climate_on", "Everyday", "R2 climate running", snapshot = r2.copy(preconditioning = true, cabinTemp = 88)),
        DemoScenario(
            "r2_heat_on", "Everyday", "R2 wheel and seat heat on",
            snapshot = r2.copy(preconditioning = true, steeringHeat = true, driverSeatHeat = HeatLevel.MEDIUM, cabinTemp = 41),
        ),
        DemoScenario(
            "r2_fast_charging", "Everyday", "R2 fast charging",
            snapshot = r2.copy(batteryPct = 34, rangeValue = 98, chargeState = ChargeState.CHARGING, chargeMinutesLeft = 21, chargePowerKw = 187.4, cabinTemp = 66),
        ),

        // Battery ring
        DemoScenario("batt_0", "Battery ring", "0%", snapshot = battery(0, 0)),
        DemoScenario("batt_50", "Battery ring", "50%", snapshot = battery(50, 143)),
        DemoScenario(
            "batt_80", "Battery ring", "80% at 80% limit",
            snapshot = battery(80, 230, limit = 80, charge = ChargeState.COMPLETE),
        ),
        DemoScenario("batt_100", "Battery ring", "100%", snapshot = battery(100, 287, limit = 100, charge = ChargeState.COMPLETE)),
        DemoScenario("batt_missing", "Battery ring", "Charge not reported", snapshot = battery(null, 218)),

        // Liftgate
        DemoScenario("lift_opening", "Liftgate", "Opening", snapshot = r2.copy(rearState = ClosureState.OPENING)),
        DemoScenario("lift_open", "Liftgate", "Open", snapshot = r2.copy(rearState = ClosureState.OPEN)),
        DemoScenario("lift_closing", "Liftgate", "Closing", snapshot = r2.copy(rearState = ClosureState.CLOSING)),
        DemoScenario(
            "lift_unsupported", "Liftgate", "Not verified (status only)",
            snapshot = r2.copy(supportedActions = R2_ACTIONS - LIFTGATE_OPEN - LIFTGATE_CLOSE),
        ),

        // Frunk
        DemoScenario("frunk_opening", "Frunk", "Opening", snapshot = r2.copy(frunkState = ClosureState.OPENING)),
        DemoScenario("frunk_open", "Frunk", "Open (close by hand)", snapshot = r2.copy(frunkState = ClosureState.OPEN)),

        // Vehicles
        DemoScenario("r1t_gen1", "Vehicles", "R1T (before 2025)", snapshot = r1t),
        DemoScenario("r1t_gen2", "Vehicles", "R1T (2025 on)", snapshot = r1t.copy(batteryPct = 83, rangeValue = 301)),
        DemoScenario("r1t_tailgate_open", "Vehicles", "R1T tailgate open", snapshot = r1t.copy(rearState = ClosureState.OPEN)),
        DemoScenario("r1s_gen1", "Vehicles", "R1S (before 2025)", snapshot = r1s),
        DemoScenario("r1s_gen2", "Vehicles", "R1S (2025 on)", snapshot = r1s.copy(batteryPct = 90, rangeValue = 342)),
        DemoScenario(
            "telemetry_only", "Vehicles", "Telemetry only",
            snapshot = VehicleSnapshot(
                vehicleModel = null,
                rearKind = RearKind.NONE,
                batteryPct = 64,
                rangeValue = 190,
                rangeUnit = DistanceUnit.MILES,
                lockState = LockState.LOCKED,
                chargeState = ChargeState.UNPLUGGED,
            ),
        ),
        DemoScenario(
            "metric", "Vehicles", "R2 in km and °C",
            snapshot = r2.copy(rangeValue = 351, rangeUnit = DistanceUnit.KILOMETERS, cabinTemp = 40, targetTemp = 22, tempUnit = TempUnit.CELSIUS),
        ),

        DemoScenario("name_long", "Vehicles", "Long vehicle name", snapshot = r2.copy(vehicleName = "Juniper the Wandering Wagon")),
        DemoScenario("name_none", "Vehicles", "No vehicle name", snapshot = r2.copy(vehicleName = null)),

        // Trouble
        DemoScenario("stale_vehicle", "Trouble", "Vehicle data stale", snapshot = r2.copy(health = VehicleHealth.STALE)),
        DemoScenario("freshness_unknown", "Trouble", "Freshness unknown", snapshot = r2.copy(health = VehicleHealth.UNKNOWN)),
        DemoScenario(
            "ha_offline", "Trouble", "HA offline, cached data",
            snapshot = r2, readAge = Duration.ofMinutes(50), readIssue = ReadIssue.OFFLINE,
        ),
        DemoScenario(
            "old_read", "Trouble", "Last read 2 days ago",
            snapshot = r2, readAge = Duration.ofHours(49), readIssue = ReadIssue.OFFLINE,
        ),
        DemoScenario(
            "auth_expired", "Trouble", "Sign-in expired",
            snapshot = r2, readAge = Duration.ofMinutes(12), readIssue = ReadIssue.AUTH_EXPIRED,
        ),
        DemoScenario(
            "missing_package", "Trouble", "HA package missing",
            snapshot = null, readIssue = ReadIssue.MISSING_PACKAGE,
        ),
        DemoScenario(
            "partial_missing", "Trouble", "Some sensors missing",
            snapshot = r2.copy(rangeValue = null, cabinTemp = null, targetTemp = null, chargeState = null, chargeLimitPct = null, frunkState = null, supportedActions = R2_ACTIONS - FRUNK_OPEN),
        ),
        DemoScenario("not_confirmed", "Trouble", "Command not confirmed", snapshot = r2.copy(lockState = LockState.UNLOCKED), commandsTakeEffect = false),
        DemoScenario(
            "pet_comfort", "Trouble", "Protected climate mode",
            snapshot = r2.copy(preconditioning = true, cabinTemp = 70), blockedActions = setOf(CLIMATE_START, CLIMATE_STOP),
        ),
        DemoScenario("lock_jammed", "Trouble", "Lock jammed", snapshot = r2.copy(lockState = LockState.JAMMED)),
        DemoScenario("alarm_sounding", "Trouble", "Alarm sounding", snapshot = r2.copy(alarmSounding = true)),
        DemoScenario("unexpected_values", "Trouble", "Unrecognized states", snapshot = r2.copy(lockState = LockState.UNKNOWN, rearState = ClosureState.UNKNOWN, frunkState = ClosureState.UNAVAILABLE, chargeState = ChargeState.UNKNOWN)),
        DemoScenario("charge_fault", "Trouble", "Charging fault", snapshot = r2.copy(chargeState = ChargeState.FAULT)),
        DemoScenario("schema_newer", "Trouble", "Newer HA package schema", snapshot = r2.copy(schemaVersion = 2)),
        DemoScenario(NOT_CONFIGURED_ID, "Trouble", "Not set up", configured = false),

        // Connectivity
        DemoScenario(
            "conn_cell_only", "Connectivity", "Away from Wi-Fi",
            // The network name, signal, band and speed are left over from the last connection and must not be shown.
            snapshot = r2.copy(wifiStatus = WifiStatus.NOT_CONNECTED, cellDbm = -79),
        ),
        DemoScenario(
            "conn_none", "Connectivity", "Connectivity not reported",
            snapshot = r2.copy(wifiStatus = null, wifiSsid = null, wifiDbm = null, wifiMhz = null, wifiMbps = null, cellCarrier = null, cellMode = null, cellDbm = null),
        ),

        // Tires
        DemoScenario(
            "tires_warning", "Tires", "One tire: check now",
            snapshot = r2.copy(
                tirePressures = tirePressures(42.3, 42.0, 36.2, 42.8),
                tireStatuses = r2.tireStatuses + (TirePosition.REAR_LEFT to TireStatus.WARNING_HARD),
            ),
        ),
        DemoScenario(
            "tires_puncture", "Tires", "Puncture, one tire missing",
            snapshot = r2.copy(
                tirePressures = tirePressures(42.3, 11.6, 43.1, 42.8) - TirePosition.REAR_LEFT,
                tireStatuses = r2.tireStatuses - TirePosition.REAR_LEFT + (TirePosition.FRONT_RIGHT to TireStatus.WARNING_PUNCTURE),
            ),
        ),
        DemoScenario(
            "tires_bar", "Tires", "Tire pressure in bar",
            snapshot = r2.copy(tireUnit = PressureUnit.BAR, tirePressures = tirePressures(2.92, 2.9, 2.97, 2.95)),
        ),
        DemoScenario(
            "tires_none", "Tires", "Tires not reported",
            snapshot = r2.copy(tireUnit = null, tirePressures = emptyMap(), tireStatuses = emptyMap()),
        ),

        // Doors
        DemoScenario("doors_one_open", "Doors", "One door open", snapshot = r2.copy(doors = r2.doors + (DoorPosition.REAR_LEFT to ClosureState.OPEN))),
        DemoScenario(
            "doors_all_open", "Doors", "Everything open",
            snapshot = r2.copy(
                lockState = LockState.UNLOCKED,
                doors = DoorPosition.entries.associateWith { ClosureState.OPEN },
                frunkState = ClosureState.OPEN,
                rearState = ClosureState.OPEN,
            ),
        ),
        DemoScenario("doors_one_missing", "Doors", "One door not reported", snapshot = r2.copy(doors = r2.doors - DoorPosition.FRONT_RIGHT)),
        DemoScenario("doors_none", "Doors", "Doors not reported", snapshot = r2.copy(doors = emptyMap())),
    )

    fun byId(id: String?): DemoScenario = all.firstOrNull { it.id == id } ?: all.first { it.id == DEFAULT_ID }
}

/**
 * Stands in for the checks the Home Assistant package will make: an action is allowed only
 * if this install supports it, no guard blocks it, update health is good and the current
 * state makes it meaningful.
 */
object DemoGuards {
    fun allowed(s: VehicleSnapshot, blocked: Set<VehicleAction>): Set<VehicleAction> {
        if (s.health != VehicleHealth.OK) return emptySet()
        return s.supportedActions.filterTo(mutableSetOf()) { action ->
            action !in blocked && when (action) {
                CLIMATE_START -> s.preconditioning == false
                CLIMATE_STOP -> s.preconditioning == true
                LOCK -> s.lockState == LockState.UNLOCKED
                UNLOCK -> s.lockState == LockState.LOCKED
                LIFTGATE_OPEN -> s.rearKind == RearKind.LIFTGATE && s.rearState == ClosureState.CLOSED
                LIFTGATE_CLOSE -> s.rearKind == RearKind.LIFTGATE && s.rearState == ClosureState.OPEN
                TAILGATE_DROP -> s.rearKind == RearKind.TAILGATE && s.rearState == ClosureState.CLOSED
                FRUNK_OPEN -> s.frunkState == ClosureState.CLOSED
                STEERING_HEAT_ON -> s.steeringHeat == false
                STEERING_HEAT_OFF -> s.steeringHeat == true
                DRIVER_SEAT_HEAT_ON -> s.driverSeatHeat == HeatLevel.OFF
                DRIVER_SEAT_HEAT_OFF -> s.driverSeatHeat != null && s.driverSeatHeat != HeatLevel.OFF
                ALARM_ON -> s.alarmSounding == false
                ALARM_OFF -> s.alarmSounding == true
            }
        }
    }
}
