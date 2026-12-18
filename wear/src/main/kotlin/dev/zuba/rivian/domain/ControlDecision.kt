package dev.zuba.rivian.domain

/** Icon keyed to the observed state, never to the hoped-for result of a command. */
enum class ControlIcon {
    CLIMATE_OFF, CLIMATE_ON,
    LOCK_CLOSED, LOCK_OPEN, LOCK_UNKNOWN,
    LIFTGATE_CLOSED, LIFTGATE_OPEN,
    TAILGATE_CLOSED, TAILGATE_OPEN,
    FRUNK_CLOSED, FRUNK_OPEN,
    STEERING_HEAT_OFF, STEERING_HEAT_ON,
    SEAT_HEAT_OFF, SEAT_HEAT_ON,
    ALARM_OFF, ALARM_ON,
}

/** What pressing a control would do, if anything. */
sealed interface Press {
    /** Status only. Nothing is sent. */
    data object None : Press
    /** Safe to send after one explicit press. */
    data class OneTap(val action: VehicleAction) : Press
    /** Needs a second, explicit confirmation on a watch screen. */
    data class Confirm(val action: VehicleAction, val title: String, val detail: String) : Press

    val actionOrNull: VehicleAction?
        get() = when (this) {
            is OneTap -> action
            is Confirm -> action
            None -> null
        }
}

/**
 * Everything a renderer needs for one control. Tile and details screens both render this;
 * neither decides anything on its own.
 */
data class ControlUi(
    val id: ControlId,
    val name: String,
    val icon: ControlIcon,
    /** Observed state in words, e.g. "Locked". */
    val stateLabel: String,
    /** Short verb for the available action, e.g. "Unlock". Null when status only. */
    val verb: String?,
    val press: Press,
    /** A command or movement is in progress; show progress and ignore taps. */
    val busy: Boolean = false,
    /** Extra guidance, e.g. "Close manually". */
    val note: String? = null,
    /** Observed to be running right now (climate on, heat on, alarm sounding): drawn highlighted. */
    val active: Boolean = false,
) {
    /** Spoken label: observed state first, then the action, e.g. "Liftgate closed. Open liftgate." */
    val contentDescription: String
        get() = buildString {
            append(name).append(' ').append(stateLabel.lowercase()).append('.')
            if (verb != null) append(' ').append(verb).append(' ').append(name.lowercase()).append('.')
            if (note != null) append(' ').append(note).append('.')
        }
}

/** Conditions outside the snapshot that gate every command. */
data class CommandGate(
    /** Setup done, last read succeeded, schema understood and vehicle health is OK. */
    val dataTrusted: Boolean,
    /** Watch has a screen lock and is unlocked. */
    val deviceSecure: Boolean,
    /** A command is pending or unconfirmed; block everything until it resolves. */
    val commandInFlight: Boolean,
    val pendingAction: VehicleAction? = null,
) {
    val open: Boolean get() = dataTrusted && deviceSecure && !commandInFlight
}

/**
 * The single place that turns observed state into an offered action. One function per
 * control, shared by the tile and the details screen. Returns null when the vehicle has
 * neither state nor capability for that function, in which case the control is hidden.
 */
object ControlDecisions {

    fun all(snapshot: VehicleSnapshot, gate: CommandGate): List<ControlUi> =
        listOfNotNull(
            climate(snapshot, gate), lock(snapshot, gate),
            steeringHeat(snapshot, gate), seatHeat(snapshot, gate),
            rear(snapshot, gate), frunk(snapshot, gate),
            alarm(snapshot, gate),
        )

    fun forControl(id: ControlId, snapshot: VehicleSnapshot, gate: CommandGate): ControlUi? = when (id) {
        ControlId.CLIMATE -> climate(snapshot, gate)
        ControlId.LOCK -> lock(snapshot, gate)
        ControlId.REAR -> rear(snapshot, gate)
        ControlId.FRUNK -> frunk(snapshot, gate)
        ControlId.STEERING_HEAT -> steeringHeat(snapshot, gate)
        ControlId.SEAT_HEAT -> seatHeat(snapshot, gate)
        ControlId.ALARM -> alarm(snapshot, gate)
    }

    /** An action is offered only if verified for this install, safe right now, and the gate is open. */
    private fun VehicleSnapshot.permits(action: VehicleAction, gate: CommandGate): Boolean =
        gate.open && action in supportedActions && action in allowedActions

    private fun VehicleSnapshot.supportsAny(vararg actions: VehicleAction): Boolean =
        actions.any { it in supportedActions }

    fun climate(s: VehicleSnapshot, gate: CommandGate): ControlUi? {
        val running = s.preconditioning
        if (running == null && !s.supportsAny(VehicleAction.CLIMATE_START, VehicleAction.CLIMATE_STOP)) return null
        val pending = gate.pendingAction
        val busy = pending == VehicleAction.CLIMATE_START || pending == VehicleAction.CLIMATE_STOP
        val stateLabel = when {
            pending == VehicleAction.CLIMATE_START -> "Starting…"
            pending == VehicleAction.CLIMATE_STOP -> "Stopping…"
            running == true -> "On"
            running == false -> "Off"
            else -> "Unknown"
        }
        val action = when (running) {
            true -> VehicleAction.CLIMATE_STOP
            false -> VehicleAction.CLIMATE_START
            null -> null
        }
        val offered = action?.takeIf { s.permits(it, gate) }
        return ControlUi(
            id = ControlId.CLIMATE,
            name = "Climate",
            icon = if (running == true) ControlIcon.CLIMATE_ON else ControlIcon.CLIMATE_OFF,
            stateLabel = stateLabel,
            verb = when (offered) {
                VehicleAction.CLIMATE_START -> "Start"
                VehicleAction.CLIMATE_STOP -> "Stop"
                else -> null
            },
            press = offered?.let { Press.OneTap(it) } ?: Press.None,
            busy = busy,
            active = running == true,
        )
    }

    fun steeringHeat(s: VehicleSnapshot, gate: CommandGate): ControlUi? {
        val on = s.steeringHeat
        if (on == null && !s.supportsAny(VehicleAction.STEERING_HEAT_ON, VehicleAction.STEERING_HEAT_OFF)) return null
        return heatControl(
            s, gate, ControlId.STEERING_HEAT, "Wheel heat", on,
            onLabel = "On",
            turnOn = VehicleAction.STEERING_HEAT_ON, turnOff = VehicleAction.STEERING_HEAT_OFF,
            iconOn = ControlIcon.STEERING_HEAT_ON, iconOff = ControlIcon.STEERING_HEAT_OFF,
        )
    }

    /** The driver's seat only. The level is whatever the vehicle reports; turning on asks for one fixed level. */
    fun seatHeat(s: VehicleSnapshot, gate: CommandGate): ControlUi? {
        val level = s.driverSeatHeat
        if (level == null && !s.supportsAny(VehicleAction.DRIVER_SEAT_HEAT_ON, VehicleAction.DRIVER_SEAT_HEAT_OFF)) return null
        return heatControl(
            s, gate, ControlId.SEAT_HEAT, "Seat heat", level?.let { it != HeatLevel.OFF },
            onLabel = when (level) {
                HeatLevel.LOW -> "Low"
                HeatLevel.MEDIUM -> "Medium"
                else -> "High"
            },
            turnOn = VehicleAction.DRIVER_SEAT_HEAT_ON, turnOff = VehicleAction.DRIVER_SEAT_HEAT_OFF,
            iconOn = ControlIcon.SEAT_HEAT_ON, iconOff = ControlIcon.SEAT_HEAT_OFF,
        )
    }

    /** A heater that is observed on or off and offers only the explicit opposite. Never a toggle. */
    private fun heatControl(
        s: VehicleSnapshot,
        gate: CommandGate,
        id: ControlId,
        name: String,
        on: Boolean?,
        onLabel: String,
        turnOn: VehicleAction,
        turnOff: VehicleAction,
        iconOn: ControlIcon,
        iconOff: ControlIcon,
    ): ControlUi {
        val pending = gate.pendingAction
        val action = when (on) {
            true -> turnOff
            false -> turnOn
            null -> null
        }
        val offered = action?.takeIf { s.permits(it, gate) }
        return ControlUi(
            id = id,
            name = name,
            icon = if (on == true) iconOn else iconOff,
            stateLabel = when {
                pending == turnOn -> "Turning on…"
                pending == turnOff -> "Turning off…"
                on == true -> onLabel
                on == false -> "Off"
                else -> "Unknown"
            },
            verb = when (offered) {
                turnOn -> "Turn on"
                turnOff -> "Turn off"
                else -> null
            },
            press = offered?.let { Press.OneTap(it) } ?: Press.None,
            busy = pending == turnOn || pending == turnOff,
            active = on == true,
        )
    }

    /** Sounding the alarm always asks first. Stopping it is one tap. */
    fun alarm(s: VehicleSnapshot, gate: CommandGate): ControlUi? {
        val sounding = s.alarmSounding
        if (sounding == null && !s.supportsAny(VehicleAction.ALARM_ON, VehicleAction.ALARM_OFF)) return null
        val pending = gate.pendingAction
        val press: Press = when (sounding) {
            false ->
                if (s.permits(VehicleAction.ALARM_ON, gate)) {
                    Press.Confirm(VehicleAction.ALARM_ON, "Sound alarm?", "The vehicle's alarm will sound.")
                } else Press.None
            true -> if (s.permits(VehicleAction.ALARM_OFF, gate)) Press.OneTap(VehicleAction.ALARM_OFF) else Press.None
            null -> Press.None
        }
        return ControlUi(
            id = ControlId.ALARM,
            name = "Alarm",
            icon = if (sounding == true) ControlIcon.ALARM_ON else ControlIcon.ALARM_OFF,
            stateLabel = when {
                pending == VehicleAction.ALARM_ON -> "Starting…"
                pending == VehicleAction.ALARM_OFF -> "Stopping…"
                sounding == true -> "Sounding"
                sounding == false -> "Off"
                else -> "Unknown"
            },
            verb = when (press.actionOrNull) {
                VehicleAction.ALARM_ON -> "Sound"
                VehicleAction.ALARM_OFF -> "Stop"
                else -> null
            },
            press = press,
            busy = pending == VehicleAction.ALARM_ON || pending == VehicleAction.ALARM_OFF,
            active = sounding == true,
        )
    }

    fun lock(s: VehicleSnapshot, gate: CommandGate): ControlUi? {
        val state = s.lockState
        if (state == null && !s.supportsAny(VehicleAction.LOCK, VehicleAction.UNLOCK)) return null
        val pending = gate.pendingAction
        val busy = pending == VehicleAction.LOCK || pending == VehicleAction.UNLOCK ||
            state == LockState.LOCKING || state == LockState.UNLOCKING
        val stateLabel = when {
            pending == VehicleAction.LOCK || state == LockState.LOCKING -> "Locking…"
            pending == VehicleAction.UNLOCK || state == LockState.UNLOCKING -> "Unlocking…"
            state == LockState.LOCKED -> "Locked"
            state == LockState.UNLOCKED -> "Unlocked"
            state == LockState.JAMMED -> "Jammed"
            else -> "Unknown"
        }
        // Only a stable, known end state can offer its opposite. Jammed, moving and unknown offer nothing.
        val press: Press = when (state) {
            LockState.LOCKED ->
                if (s.permits(VehicleAction.UNLOCK, gate)) {
                    Press.Confirm(VehicleAction.UNLOCK, "Unlock vehicle?", "The vehicle will be unlocked.")
                } else Press.None
            LockState.UNLOCKED ->
                if (s.permits(VehicleAction.LOCK, gate)) Press.OneTap(VehicleAction.LOCK) else Press.None
            else -> Press.None
        }
        return ControlUi(
            id = ControlId.LOCK,
            name = "Vehicle",
            icon = when (state) {
                LockState.LOCKED, LockState.UNLOCKING -> ControlIcon.LOCK_CLOSED
                LockState.UNLOCKED, LockState.LOCKING -> ControlIcon.LOCK_OPEN
                else -> ControlIcon.LOCK_UNKNOWN
            },
            stateLabel = stateLabel,
            verb = when (press.actionOrNull) {
                VehicleAction.UNLOCK -> "Unlock"
                VehicleAction.LOCK -> "Lock"
                else -> null
            },
            press = press,
            busy = busy,
        )
    }

    fun rear(s: VehicleSnapshot, gate: CommandGate): ControlUi? = when (s.rearKind) {
        RearKind.NONE -> null
        RearKind.LIFTGATE -> liftgate(s, gate)
        RearKind.TAILGATE -> tailgate(s, gate)
    }

    private fun liftgate(s: VehicleSnapshot, gate: CommandGate): ControlUi {
        val state = s.rearState ?: ClosureState.UNKNOWN
        val pending = gate.pendingAction
        val moving = state == ClosureState.OPENING || state == ClosureState.CLOSING
        val busy = moving || pending == VehicleAction.LIFTGATE_OPEN || pending == VehicleAction.LIFTGATE_CLOSE
        val press: Press = when (state) {
            ClosureState.CLOSED ->
                if (s.permits(VehicleAction.LIFTGATE_OPEN, gate)) {
                    Press.Confirm(VehicleAction.LIFTGATE_OPEN, "Open liftgate?", "Make sure the space behind is clear.")
                } else Press.None
            ClosureState.OPEN ->
                if (s.permits(VehicleAction.LIFTGATE_CLOSE, gate)) {
                    Press.Confirm(VehicleAction.LIFTGATE_CLOSE, "Close liftgate?", "Make sure the path is clear.")
                } else Press.None
            else -> Press.None
        }
        return ControlUi(
            id = ControlId.REAR,
            name = "Liftgate",
            icon = if (state == ClosureState.CLOSED || state == ClosureState.OPENING) {
                ControlIcon.LIFTGATE_CLOSED
            } else if (state == ClosureState.OPEN || state == ClosureState.CLOSING) {
                ControlIcon.LIFTGATE_OPEN
            } else ControlIcon.LIFTGATE_CLOSED,
            stateLabel = closureLabel(state, pending, VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE),
            verb = when (press.actionOrNull) {
                VehicleAction.LIFTGATE_OPEN -> "Open"
                VehicleAction.LIFTGATE_CLOSE -> "Close"
                else -> null
            },
            press = press,
            busy = busy,
        )
    }

    /** A drop-only tailgate: can be dropped when confirmed closed, never closed remotely. */
    private fun tailgate(s: VehicleSnapshot, gate: CommandGate): ControlUi {
        val state = s.rearState ?: ClosureState.UNKNOWN
        val pending = gate.pendingAction
        val busy = state == ClosureState.OPENING || pending == VehicleAction.TAILGATE_DROP
        val press: Press =
            if (state == ClosureState.CLOSED && s.permits(VehicleAction.TAILGATE_DROP, gate)) {
                Press.Confirm(VehicleAction.TAILGATE_DROP, "Drop tailgate?", "Make sure the space behind is clear.")
            } else Press.None
        return ControlUi(
            id = ControlId.REAR,
            name = "Tailgate",
            icon = if (state == ClosureState.OPEN) ControlIcon.TAILGATE_OPEN else ControlIcon.TAILGATE_CLOSED,
            stateLabel = closureLabel(state, pending, VehicleAction.TAILGATE_DROP, null),
            verb = if (press is Press.Confirm) "Drop" else null,
            press = press,
            busy = busy,
        )
    }

    /** Remote opening only. There is no code path that can request closing the frunk. */
    fun frunk(s: VehicleSnapshot, gate: CommandGate): ControlUi? {
        val state = s.frunkState
        if (state == null && VehicleAction.FRUNK_OPEN !in s.supportedActions) return null
        val resolved = state ?: ClosureState.UNKNOWN
        val pending = gate.pendingAction
        val busy = resolved == ClosureState.OPENING || pending == VehicleAction.FRUNK_OPEN
        val press: Press =
            if (resolved == ClosureState.CLOSED && s.permits(VehicleAction.FRUNK_OPEN, gate)) {
                Press.Confirm(VehicleAction.FRUNK_OPEN, "Open frunk?", "Make sure the area in front is clear.")
            } else Press.None
        val isR2 = s.vehicleModel?.trim()?.equals("R2", ignoreCase = true) == true
        return ControlUi(
            id = ControlId.FRUNK,
            name = "Frunk",
            icon = if (resolved == ClosureState.OPEN) ControlIcon.FRUNK_OPEN else ControlIcon.FRUNK_CLOSED,
            stateLabel = closureLabel(resolved, pending, VehicleAction.FRUNK_OPEN, null),
            verb = if (press is Press.Confirm) "Open" else null,
            press = press,
            busy = busy,
            // Only the R2 is known to close by hand; other models' mechanisms are not assumed.
            note = if (resolved == ClosureState.OPEN && isR2) "Close manually" else null,
        )
    }

    private fun closureLabel(
        state: ClosureState,
        pending: VehicleAction?,
        openAction: VehicleAction,
        closeAction: VehicleAction?,
    ): String = when {
        pending == openAction || state == ClosureState.OPENING -> "Opening…"
        (closeAction != null && pending == closeAction) || state == ClosureState.CLOSING -> "Closing…"
        state == ClosureState.OPEN -> "Open"
        state == ClosureState.CLOSED -> "Closed"
        state == ClosureState.UNAVAILABLE -> "Unavailable"
        else -> "Unknown"
    }

    /** True once a fresh read shows the state the action was meant to reach. Motion alone is not success. */
    fun targetObserved(action: VehicleAction, s: VehicleSnapshot): Boolean = when (action) {
        VehicleAction.CLIMATE_START -> s.preconditioning == true
        VehicleAction.CLIMATE_STOP -> s.preconditioning == false
        VehicleAction.LOCK -> s.lockState == LockState.LOCKED
        VehicleAction.UNLOCK -> s.lockState == LockState.UNLOCKED
        VehicleAction.LIFTGATE_OPEN -> s.rearKind == RearKind.LIFTGATE && s.rearState == ClosureState.OPEN
        VehicleAction.LIFTGATE_CLOSE -> s.rearKind == RearKind.LIFTGATE && s.rearState == ClosureState.CLOSED
        VehicleAction.TAILGATE_DROP -> s.rearKind == RearKind.TAILGATE && s.rearState == ClosureState.OPEN
        VehicleAction.FRUNK_OPEN -> s.frunkState == ClosureState.OPEN
        VehicleAction.STEERING_HEAT_ON -> s.steeringHeat == true
        VehicleAction.STEERING_HEAT_OFF -> s.steeringHeat == false
        VehicleAction.DRIVER_SEAT_HEAT_ON -> s.driverSeatHeat != null && s.driverSeatHeat != HeatLevel.OFF
        VehicleAction.DRIVER_SEAT_HEAT_OFF -> s.driverSeatHeat == HeatLevel.OFF
        VehicleAction.ALARM_ON -> s.alarmSounding == true
        VehicleAction.ALARM_OFF -> s.alarmSounding == false
    }
}
