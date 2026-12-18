package dev.zuba.rivian.testing

import dev.zuba.rivian.domain.ChargeState
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.CommandGate
import dev.zuba.rivian.domain.DistanceUnit
import dev.zuba.rivian.domain.HeatLevel
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.ReadTimeFormatter
import dev.zuba.rivian.domain.RearKind
import dev.zuba.rivian.domain.TempUnit
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleSnapshot
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.TestCoroutineScheduler

/** 2026-12-16 16:12 UTC: a fixed "now" so every time-based assertion is repeatable. */
val NOW: Instant = Instant.parse("2026-12-16T16:12:00Z")

val UTC_FORMATTER = ReadTimeFormatter(ZoneOffset.UTC)

/** A clock that moves only when the coroutine test scheduler does. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SchedulerClock(private val scheduler: TestCoroutineScheduler, private val base: Instant = NOW) : Clock() {
    override fun instant(): Instant = base.plusMillis(scheduler.currentTime)
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
}

val ALL_R2_ACTIONS = setOf(
    VehicleAction.CLIMATE_START, VehicleAction.CLIMATE_STOP, VehicleAction.LOCK, VehicleAction.UNLOCK,
    VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE, VehicleAction.FRUNK_OPEN,
)

/** An R2 with everything verified and every action currently allowed, so a test can remove what it needs. */
fun r2(
    lock: LockState? = LockState.LOCKED,
    rear: ClosureState? = ClosureState.CLOSED,
    frunk: ClosureState? = ClosureState.CLOSED,
    preconditioning: Boolean? = false,
    supported: Set<VehicleAction> = ALL_R2_ACTIONS,
    allowed: Set<VehicleAction> = supported,
) = VehicleSnapshot(
    vehicleModel = "R2",
    rearKind = RearKind.LIFTGATE,
    supportedActions = supported,
    allowedActions = allowed,
    batteryPct = 76,
    rangeValue = 218,
    rangeUnit = DistanceUnit.MILES,
    lockState = lock,
    rearState = rear,
    frunkState = frunk,
    chargeState = ChargeState.CHARGING,
    chargeLimitPct = 80,
    chargeMinutesLeft = 42,
    cabinTemp = 104,
    targetTemp = 72,
    tempUnit = TempUnit.FAHRENHEIT,
    preconditioning = preconditioning,
)

val COMFORT_ACTIONS = setOf(
    VehicleAction.STEERING_HEAT_ON, VehicleAction.STEERING_HEAT_OFF,
    VehicleAction.DRIVER_SEAT_HEAT_ON, VehicleAction.DRIVER_SEAT_HEAT_OFF,
    VehicleAction.ALARM_ON, VehicleAction.ALARM_OFF,
)

/** The same R2 with wheel heat, driver seat heat and the alarm reported, verified and allowed. */
fun r2Comfort(
    wheel: Boolean? = false,
    seat: HeatLevel? = HeatLevel.OFF,
    alarm: Boolean? = false,
    supported: Set<VehicleAction> = ALL_R2_ACTIONS + COMFORT_ACTIONS,
    allowed: Set<VehicleAction> = supported,
) = r2(supported = supported, allowed = allowed).copy(steeringHeat = wheel, driverSeatHeat = seat, alarmSounding = alarm)

val OPEN_GATE = CommandGate(dataTrusted = true, deviceSecure = true, commandInFlight = false)
