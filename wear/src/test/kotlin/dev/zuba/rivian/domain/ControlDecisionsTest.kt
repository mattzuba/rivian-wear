package dev.zuba.rivian.domain

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.testing.ALL_R2_ACTIONS
import dev.zuba.rivian.testing.COMFORT_ACTIONS
import dev.zuba.rivian.testing.OPEN_GATE
import dev.zuba.rivian.testing.r2
import dev.zuba.rivian.testing.r2Comfort
import org.junit.Test

class ControlDecisionsTest {

    // ---- Lock ----

    @Test fun `locked offers unlock with confirmation and shows a closed padlock`() {
        val ui = ControlDecisions.lock(r2(lock = LockState.LOCKED), OPEN_GATE)!!
        assertThat(ui.icon).isEqualTo(ControlIcon.LOCK_CLOSED)
        assertThat(ui.press).isInstanceOf(Press.Confirm::class.java)
        assertThat(ui.press.actionOrNull).isEqualTo(VehicleAction.UNLOCK)
        assertThat((ui.press as Press.Confirm).title).isEqualTo("Unlock vehicle?")
        assertThat(ui.contentDescription).isEqualTo("Vehicle locked. Unlock vehicle.")
    }

    @Test fun `unlocked offers lock in one tap and shows an open padlock`() {
        val ui = ControlDecisions.lock(r2(lock = LockState.UNLOCKED), OPEN_GATE)!!
        assertThat(ui.icon).isEqualTo(ControlIcon.LOCK_OPEN)
        assertThat(ui.press).isEqualTo(Press.OneTap(VehicleAction.LOCK))
    }

    @Test fun `moving jammed and unknown lock states offer nothing`() {
        for (state in listOf(LockState.LOCKING, LockState.UNLOCKING, LockState.JAMMED, LockState.UNKNOWN)) {
            val ui = ControlDecisions.lock(r2(lock = state), OPEN_GATE)!!
            assertThat(ui.press).isEqualTo(Press.None)
            assertThat(ui.verb).isNull()
        }
        assertThat(ControlDecisions.lock(r2(lock = LockState.LOCKING), OPEN_GATE)!!.busy).isTrue()
    }

    @Test fun `the icon tracks the observed state while a command is pending`() {
        // Lock was requested but Home Assistant still reports unlocked: keep the open padlock.
        val gate = OPEN_GATE.copy(commandInFlight = true, pendingAction = VehicleAction.LOCK)
        val ui = ControlDecisions.lock(r2(lock = LockState.UNLOCKED), gate)!!
        assertThat(ui.icon).isEqualTo(ControlIcon.LOCK_OPEN)
        assertThat(ui.stateLabel).isEqualTo("Locking…")
        assertThat(ui.busy).isTrue()
        assertThat(ui.press).isEqualTo(Press.None)
    }

    @Test fun `lock is hidden only when there is neither state nor capability`() {
        val bare = r2(lock = null, supported = emptySet())
        assertThat(ControlDecisions.lock(bare, OPEN_GATE)).isNull()
        // State without capability is a status-only control, not a hidden one.
        val statusOnly = ControlDecisions.lock(r2(lock = LockState.LOCKED, supported = emptySet()), OPEN_GATE)!!
        assertThat(statusOnly.press).isEqualTo(Press.None)
    }

    // ---- Climate ----

    @Test fun `climate offers start when off and stop when running`() {
        val off = ControlDecisions.climate(r2(preconditioning = false), OPEN_GATE)!!
        assertThat(off.press).isEqualTo(Press.OneTap(VehicleAction.CLIMATE_START))
        assertThat(off.verb).isEqualTo("Start")
        assertThat(off.icon).isEqualTo(ControlIcon.CLIMATE_OFF)

        val on = ControlDecisions.climate(r2(preconditioning = true), OPEN_GATE)!!
        assertThat(on.press).isEqualTo(Press.OneTap(VehicleAction.CLIMATE_STOP))
        assertThat(on.verb).isEqualTo("Stop")
        assertThat(on.icon).isEqualTo(ControlIcon.CLIMATE_ON)
    }

    @Test fun `unknown preconditioning is status only and never guessed as off`() {
        val ui = ControlDecisions.climate(r2(preconditioning = null), OPEN_GATE)!!
        assertThat(ui.press).isEqualTo(Press.None)
        assertThat(ui.stateLabel).isEqualTo("Unknown")
    }

    @Test fun `a protected climate mode leaves climate status only`() {
        // Home Assistant withholds both climate actions from allowed_actions.
        val guarded = r2(preconditioning = true, allowed = ALL_R2_ACTIONS - VehicleAction.CLIMATE_START - VehicleAction.CLIMATE_STOP)
        val ui = ControlDecisions.climate(guarded, OPEN_GATE)!!
        assertThat(ui.press).isEqualTo(Press.None)
        assertThat(ui.stateLabel).isEqualTo("On")
    }

    // ---- Rear cargo ----

    @Test fun `liftgate offers open when closed and close when open, both confirmed`() {
        val closed = ControlDecisions.rear(r2(rear = ClosureState.CLOSED), OPEN_GATE)!!
        assertThat(closed.name).isEqualTo("Liftgate")
        assertThat(closed.press).isInstanceOf(Press.Confirm::class.java)
        assertThat(closed.press.actionOrNull).isEqualTo(VehicleAction.LIFTGATE_OPEN)
        assertThat(closed.contentDescription).isEqualTo("Liftgate closed. Open liftgate.")

        val open = ControlDecisions.rear(r2(rear = ClosureState.OPEN), OPEN_GATE)!!
        assertThat(open.press).isInstanceOf(Press.Confirm::class.java)
        assertThat(open.press.actionOrNull).isEqualTo(VehicleAction.LIFTGATE_CLOSE)
        assertThat(open.icon).isEqualTo(ControlIcon.LIFTGATE_OPEN)
    }

    @Test fun `liftgate directions are enabled independently`() {
        val openOnly = r2(rear = ClosureState.OPEN, supported = ALL_R2_ACTIONS - VehicleAction.LIFTGATE_CLOSE)
        assertThat(ControlDecisions.rear(openOnly, OPEN_GATE)!!.press).isEqualTo(Press.None)
        val closedStillWorks = openOnly.copy(rearState = ClosureState.CLOSED)
        assertThat(ControlDecisions.rear(closedStillWorks, OPEN_GATE)!!.press.actionOrNull).isEqualTo(VehicleAction.LIFTGATE_OPEN)
    }

    @Test fun `a moving unknown or unavailable liftgate offers nothing`() {
        for (state in listOf(ClosureState.OPENING, ClosureState.CLOSING, ClosureState.UNKNOWN, ClosureState.UNAVAILABLE)) {
            assertThat(ControlDecisions.rear(r2(rear = state), OPEN_GATE)!!.press).isEqualTo(Press.None)
        }
    }

    @Test fun `tailgate can only be dropped and never offers close or a liftgate action`() {
        val truck = r2(supported = setOf(VehicleAction.TAILGATE_DROP, VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE))
            .copy(vehicleModel = "R1T", rearKind = RearKind.TAILGATE)
        val closed = ControlDecisions.rear(truck, OPEN_GATE)!!
        assertThat(closed.name).isEqualTo("Tailgate")
        assertThat(closed.press.actionOrNull).isEqualTo(VehicleAction.TAILGATE_DROP)
        assertThat(closed.verb).isEqualTo("Drop")

        val open = ControlDecisions.rear(truck.copy(rearState = ClosureState.OPEN), OPEN_GATE)!!
        assertThat(open.press).isEqualTo(Press.None)
        assertThat(open.stateLabel).isEqualTo("Open")
        assertThat(open.icon).isEqualTo(ControlIcon.TAILGATE_OPEN)
    }

    @Test fun `no rear mapping means no rear control`() {
        assertThat(ControlDecisions.rear(r2().copy(rearKind = RearKind.NONE), OPEN_GATE)).isNull()
    }

    // ---- Frunk ----

    @Test fun `frunk opens when closed and is never offered a close`() {
        val closed = ControlDecisions.frunk(r2(frunk = ClosureState.CLOSED), OPEN_GATE)!!
        assertThat(closed.press.actionOrNull).isEqualTo(VehicleAction.FRUNK_OPEN)

        val open = ControlDecisions.frunk(r2(frunk = ClosureState.OPEN), OPEN_GATE)!!
        assertThat(open.press).isEqualTo(Press.None)
        assertThat(open.note).isEqualTo("Close manually")
        assertThat(open.contentDescription).isEqualTo("Frunk open. Close manually.")
    }

    @Test fun `only the R2 is told to close the frunk manually`() {
        val r1s = r2(frunk = ClosureState.OPEN).copy(vehicleModel = "R1S")
        assertThat(ControlDecisions.frunk(r1s, OPEN_GATE)!!.note).isNull()
    }

    @Test fun `no frunk close command exists anywhere`() {
        assertThat(VehicleAction.fromWire("frunk_close")).isNull()
        assertThat(VehicleAction.fromWire("tailgate_close")).isNull()
        assertThat(VehicleAction.entries.map { it.wire }).containsExactly(
            "climate_start", "climate_stop", "lock", "unlock", "liftgate_open", "liftgate_close", "tailgate_drop", "frunk_open",
            "steering_heat_on", "steering_heat_off", "driver_seat_heat_on", "driver_seat_heat_off", "alarm_on", "alarm_off",
        )
        assertThat(VehicleAction.fromWire("toggle")).isNull()
        assertThat(VehicleAction.fromWire("alarm_toggle")).isNull()
    }

    // ---- Wheel heat, seat heat and alarm ----

    @Test fun `wheel heat offers only the explicit opposite of what is observed, in one tap`() {
        val off = ControlDecisions.steeringHeat(r2Comfort(wheel = false), OPEN_GATE)!!
        assertThat(off.press).isEqualTo(Press.OneTap(VehicleAction.STEERING_HEAT_ON))
        assertThat(off.icon).isEqualTo(ControlIcon.STEERING_HEAT_OFF)
        assertThat(off.active).isFalse()
        assertThat(off.contentDescription).isEqualTo("Wheel heat off. Turn on wheel heat.")
        val on = ControlDecisions.steeringHeat(r2Comfort(wheel = true), OPEN_GATE)!!
        assertThat(on.press).isEqualTo(Press.OneTap(VehicleAction.STEERING_HEAT_OFF))
        assertThat(on.icon).isEqualTo(ControlIcon.STEERING_HEAT_ON)
        assertThat(on.active).isTrue()
        val unknown = ControlDecisions.steeringHeat(r2Comfort(wheel = null), OPEN_GATE)!!
        assertThat(unknown.press).isEqualTo(Press.None)
        assertThat(unknown.stateLabel).isEqualTo("Unknown")
    }

    @Test fun `driver seat heat shows the observed level and offers on only from off`() {
        val off = ControlDecisions.seatHeat(r2Comfort(seat = HeatLevel.OFF), OPEN_GATE)!!
        assertThat(off.press).isEqualTo(Press.OneTap(VehicleAction.DRIVER_SEAT_HEAT_ON))
        assertThat(off.stateLabel).isEqualTo("Off")
        for ((level, label) in listOf(HeatLevel.LOW to "Low", HeatLevel.MEDIUM to "Medium", HeatLevel.HIGH to "High")) {
            val on = ControlDecisions.seatHeat(r2Comfort(seat = level), OPEN_GATE)!!
            assertThat(on.stateLabel).isEqualTo(label)
            assertThat(on.press).isEqualTo(Press.OneTap(VehicleAction.DRIVER_SEAT_HEAT_OFF))
            assertThat(on.icon).isEqualTo(ControlIcon.SEAT_HEAT_ON)
        }
        assertThat(ControlDecisions.seatHeat(r2Comfort(seat = null), OPEN_GATE)!!.press).isEqualTo(Press.None)
    }

    @Test fun `sounding the alarm needs confirmation and stopping it is one tap`() {
        val quiet = ControlDecisions.alarm(r2Comfort(alarm = false), OPEN_GATE)!!
        assertThat(quiet.press).isInstanceOf(Press.Confirm::class.java)
        assertThat(quiet.press.actionOrNull).isEqualTo(VehicleAction.ALARM_ON)
        assertThat((quiet.press as Press.Confirm).title).isEqualTo("Sound alarm?")
        assertThat(quiet.contentDescription).isEqualTo("Alarm off. Sound alarm.")
        val sounding = ControlDecisions.alarm(r2Comfort(alarm = true), OPEN_GATE)!!
        assertThat(sounding.press).isEqualTo(Press.OneTap(VehicleAction.ALARM_OFF))
        assertThat(sounding.stateLabel).isEqualTo("Sounding")
        assertThat(sounding.active).isTrue()
        assertThat(ControlDecisions.alarm(r2Comfort(alarm = null), OPEN_GATE)!!.press).isEqualTo(Press.None)
    }

    @Test fun `heat and alarm controls are hidden with neither state nor capability, and status only without capability`() {
        val bare = r2()
        assertThat(ControlDecisions.steeringHeat(bare, OPEN_GATE)).isNull()
        assertThat(ControlDecisions.seatHeat(bare, OPEN_GATE)).isNull()
        assertThat(ControlDecisions.alarm(bare, OPEN_GATE)).isNull()
        // Reported but not verified for this install: shown, never pressable.
        val readOnly = r2Comfort(wheel = true, seat = HeatLevel.HIGH, alarm = true, supported = ALL_R2_ACTIONS, allowed = ALL_R2_ACTIONS + COMFORT_ACTIONS)
        for (id in listOf(ControlId.STEERING_HEAT, ControlId.SEAT_HEAT, ControlId.ALARM)) {
            val ui = ControlDecisions.forControl(id, readOnly, OPEN_GATE)!!
            assertThat(ui.press).isEqualTo(Press.None)
            assertThat(ui.verb).isNull()
        }
        // Supported but not allowed right now, and every closed gate: nothing either.
        val notAllowed = r2Comfort(allowed = emptySet())
        val closedGates = listOf(OPEN_GATE.copy(dataTrusted = false), OPEN_GATE.copy(deviceSecure = false), OPEN_GATE.copy(commandInFlight = true))
        for (id in listOf(ControlId.STEERING_HEAT, ControlId.SEAT_HEAT, ControlId.ALARM)) {
            assertThat(ControlDecisions.forControl(id, notAllowed, OPEN_GATE)!!.press).isEqualTo(Press.None)
            for (gate in closedGates) assertThat(ControlDecisions.forControl(id, r2Comfort(), gate)!!.press).isEqualTo(Press.None)
        }
    }

    @Test fun `heat and alarm are confirmed only by the observed end state`() {
        assertThat(ControlDecisions.targetObserved(VehicleAction.STEERING_HEAT_ON, r2Comfort(wheel = null))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.STEERING_HEAT_ON, r2Comfort(wheel = true))).isTrue()
        assertThat(ControlDecisions.targetObserved(VehicleAction.STEERING_HEAT_OFF, r2Comfort(wheel = null))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.DRIVER_SEAT_HEAT_ON, r2Comfort(seat = null))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.DRIVER_SEAT_HEAT_ON, r2Comfort(seat = HeatLevel.LOW))).isTrue()
        assertThat(ControlDecisions.targetObserved(VehicleAction.DRIVER_SEAT_HEAT_OFF, r2Comfort(seat = HeatLevel.LOW))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.DRIVER_SEAT_HEAT_OFF, r2Comfort(seat = null))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.ALARM_ON, r2Comfort(alarm = null))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.ALARM_OFF, r2Comfort(alarm = false))).isTrue()
    }

    // ---- Gates that apply to every control ----

    @Test fun `nothing is offered unless data is trusted, the watch is secure and no command is in flight`() {
        val everything = r2(lock = LockState.UNLOCKED, rear = ClosureState.CLOSED, frunk = ClosureState.CLOSED, preconditioning = false)
        val closedGates = listOf(
            OPEN_GATE.copy(dataTrusted = false),
            OPEN_GATE.copy(deviceSecure = false),
            OPEN_GATE.copy(commandInFlight = true),
        )
        for (gate in closedGates) {
            val controls = ControlDecisions.all(everything, gate)
            assertThat(controls).hasSize(4)
            assertThat(controls.map { it.press }.distinct()).containsExactly(Press.None)
        }
    }

    @Test fun `an action must be both supported and currently allowed`() {
        val supportedNotAllowed = r2(lock = LockState.UNLOCKED, allowed = emptySet())
        assertThat(ControlDecisions.all(supportedNotAllowed, OPEN_GATE).map { it.press }.distinct()).containsExactly(Press.None)
        // Allowed without being verified for this install grants nothing either.
        val allowedNotSupported = r2(lock = LockState.UNLOCKED, supported = emptySet(), allowed = ALL_R2_ACTIONS)
        assertThat(ControlDecisions.all(allowedNotSupported, OPEN_GATE).map { it.press }.distinct()).containsExactly(Press.None)
    }

    @Test fun `controls keep a fixed order and one entry per function`() {
        val ids = ControlDecisions.all(r2(), OPEN_GATE).map { it.id }
        assertThat(ids).containsExactly(ControlId.CLIMATE, ControlId.LOCK, ControlId.REAR, ControlId.FRUNK).inOrder()
        val full = ControlDecisions.all(r2Comfort(), OPEN_GATE).map { it.id }
        assertThat(full).containsExactly(
            ControlId.CLIMATE, ControlId.LOCK, ControlId.STEERING_HEAT, ControlId.SEAT_HEAT, ControlId.REAR, ControlId.FRUNK, ControlId.ALARM,
        ).inOrder()
    }

    @Test fun `target is observed only at the end state, never during motion`() {
        assertThat(ControlDecisions.targetObserved(VehicleAction.LIFTGATE_OPEN, r2(rear = ClosureState.OPENING))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.LIFTGATE_OPEN, r2(rear = ClosureState.OPEN))).isTrue()
        assertThat(ControlDecisions.targetObserved(VehicleAction.LOCK, r2(lock = LockState.LOCKING))).isFalse()
        assertThat(ControlDecisions.targetObserved(VehicleAction.CLIMATE_START, r2(preconditioning = null))).isFalse()
        // A cover is never inferred from the lock: locking says nothing about the frunk.
        assertThat(ControlDecisions.targetObserved(VehicleAction.FRUNK_OPEN, r2(lock = LockState.UNLOCKED, frunk = ClosureState.CLOSED))).isFalse()
    }
}
