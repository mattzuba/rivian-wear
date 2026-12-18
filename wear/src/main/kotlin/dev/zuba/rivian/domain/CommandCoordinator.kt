package dev.zuba.rivian.domain

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What happened to one explicit press. */
sealed interface PressOutcome {
    /** Exactly one request was sent. This is not proof the vehicle acted. */
    data class Dispatched(val action: VehicleAction) : PressOutcome
    /** A fresh read no longer offers the action the user saw. Nothing was sent; they must choose again. */
    data object StateChanged : PressOutcome
    data class Blocked(val reason: BlockReason) : PressOutcome
    data class NotSent(val result: SendResult) : PressOutcome
}

enum class BlockReason { BUSY, DEVICE_NOT_SECURE, NEEDS_CONFIRMATION }

/**
 * Turns one explicit press into at most one request, then watches for the result by
 * reading only. Nothing here retries, queues or replays a command, and nothing here
 * runs unless [press] is called by a user-interaction path.
 */
class CommandCoordinator(
    private val repository: VehicleRepository,
    private val security: DeviceSecurity,
    private val clock: Clock,
    private val scope: CoroutineScope,
    /**
     * Read-only checks, measured from the moment Home Assistant answered the request. The
     * answer can itself take as long as a sleeping vehicle takes to wake.
     */
    private val observationOffsets: List<Duration> = DEFAULT_OBSERVATION_OFFSETS,
    /** Remembers that follow-up reads are owed, so they survive the process being killed. */
    private val observations: ObservationStore = ObservationStore.InMemory(),
    private val keeper: ObservationKeeper = ObservationKeeper.None,
) {
    private val _status = MutableStateFlow<CommandStatus>(CommandStatus.Idle)
    val status: StateFlow<CommandStatus> = _status.asStateFlow()

    private val pressInProgress = AtomicBoolean(false)
    /** True from just before the one request goes out until its follow-up reads are set up. */
    private val requestInFlight = MutableStateFlow(false)
    @Volatile private var observation: Job? = null
    private val resumeMutex = Mutex()
    private var resumed = false

    /**
     * @param control the control the user pressed
     * @param expected the action that control was offering when it was drawn
     * @param confirmed true only when the user pressed an explicit confirmation on a watch screen
     */
    suspend fun press(control: ControlId, expected: VehicleAction, confirmed: Boolean): PressOutcome =
        // Runs in the app's scope, not the caller's. A tile request or a screen that goes away
        // mid-press must not cut the one request off halfway and leave its outcome unknown.
        scope.async { pressOnce(control, expected, confirmed) }.await()

    private suspend fun pressOnce(control: ControlId, expected: VehicleAction, confirmed: Boolean): PressOutcome {
        if (!pressInProgress.compareAndSet(false, true)) return PressOutcome.Blocked(BlockReason.BUSY)
        try {
            // Follow-up reads still owed from before a restart count as a command in flight.
            resumeObservation()
            val current = _status.value
            if (current is CommandStatus.Pending || current is CommandStatus.NotConfirmed) {
                return PressOutcome.Blocked(BlockReason.BUSY)
            }
            if (!security.isSecuredAndUnlocked()) return PressOutcome.Blocked(BlockReason.DEVICE_NOT_SECURE)

            // Always decide from a read made for this press, never from what was on screen.
            val fresh = repository.refresh()
            val snapshot = fresh.snapshot
            val gate = ViewStateReducer.gate(fresh, CommandStatus.Idle, clock.instant(), deviceSecure = true)
            val offered = snapshot?.let { ControlDecisions.forControl(control, it, gate) }?.press ?: Press.None
            if (offered.actionOrNull != expected) {
                // Includes "already in the desired state". Never substitute the opposite action.
                _status.value = CommandStatus.Idle
                return PressOutcome.StateChanged
            }
            if (offered is Press.Confirm && !confirmed) return PressOutcome.Blocked(BlockReason.NEEDS_CONFIRMATION)

            val dispatchedAt = clock.instant()
            _status.value = CommandStatus.Pending(expected, dispatchedAt)
            // Written before sending: if the process dies mid-request, the next start knows to look.
            observations.save(PendingObservation(expected, dispatchedAt))
            // Asked for before the request, not after: the answer can take most of a minute
            // when the vehicle has to wake, and the app must stay alive to hear it.
            requestInFlight.value = true
            keeper.keepObserving()
            return when (val result = repository.send(expected)) {
                SendResult.Accepted, SendResult.Ambiguous -> {
                    // The reads count from the answer. Counting from the press would spend the
                    // whole watch on a slow request and report a command that worked as unconfirmed.
                    val answeredAt = clock.instant()
                    observations.save(PendingObservation(expected, answeredAt))
                    observe(expected, answeredAt)
                    PressOutcome.Dispatched(expected)
                }
                is SendResult.Rejected -> {
                    observations.clear()
                    _status.value = CommandStatus.Rejected(expected, result.reason)
                    PressOutcome.NotSent(result)
                }
                SendResult.Offline -> {
                    observations.clear()
                    _status.value = CommandStatus.Offline(expected)
                    PressOutcome.NotSent(result)
                }
            }
        } finally {
            requestInFlight.value = false
            pressInProgress.set(false)
        }
    }

    /**
     * Reads at fixed moments after [since] until the target state is seen. A timeout never
     * becomes a second command. Moments already in the past (after a restart) collapse into
     * one read now.
     */
    private fun observe(action: VehicleAction, since: Instant) {
        observation?.cancel()
        observation = scope.launch {
            var overdue = false
            for (offset in observationOffsets) {
                val due = since.plus(offset)
                if (!clock.instant().isBefore(due)) {
                    overdue = true
                    continue
                }
                if (overdue) {
                    overdue = false
                    if (targetSeen(action)) return@launch
                }
                val wait = Duration.between(clock.instant(), due)
                if (!wait.isNegative && !wait.isZero) delay(wait.toMillis())
                if (targetSeen(action)) return@launch
            }
            if (overdue && targetSeen(action)) return@launch
            observations.clear()
            _status.value = CommandStatus.NotConfirmed(action)
        }
    }

    private suspend fun targetSeen(action: VehicleAction): Boolean {
        val snapshot = repository.refresh().snapshot
        if (snapshot == null || !ControlDecisions.targetObserved(action, snapshot)) return false
        observations.clear()
        _status.value = CommandStatus.Observed(action)
        return true
    }

    /**
     * Picks up follow-up reads that were owed when the process last stopped. Reads only:
     * there is no path from here to [VehicleRepository.send]. Safe to call any number of times.
     */
    suspend fun resumeObservation() {
        resumeMutex.withLock {
            if (resumed) return
            resumed = true
            val pending = observations.load() ?: return
            if (_status.value == CommandStatus.Idle && observation?.isActive != true) {
                _status.value = CommandStatus.Pending(pending.action, pending.dispatchedAt)
                observe(pending.action, pending.dispatchedAt)
            }
        }
    }

    /**
     * Waits for a request already in flight to be answered and for the follow-up reads to
     * finish. For a keep-alive job; it waits and reads, and never sends.
     */
    suspend fun awaitObservation() {
        resumeObservation()
        requestInFlight.first { !it }
        observation?.join()
    }

    /**
     * An explicit, user-requested read (Refresh, opening details, tapping the tile footer).
     * It also resolves a finished command banner. It never sends anything.
     */
    suspend fun freshCheck(): VehicleData {
        val fresh = repository.refresh()
        val current = _status.value
        if (current !is CommandStatus.Pending && current !is CommandStatus.Idle) {
            val snapshot = fresh.snapshot
            _status.value =
                if (current is CommandStatus.NotConfirmed && snapshot != null &&
                    ControlDecisions.targetObserved(current.action, snapshot)
                ) CommandStatus.Observed(current.action) else CommandStatus.Idle
        }
        return fresh
    }

    /** Sign-out, server change or demo scenario change: drop any pending observation. */
    fun reset() {
        observation?.cancel()
        observation = null
        _status.value = CommandStatus.Idle
        scope.launch { observations.clear() }
    }

    companion object {
        val DEFAULT_OBSERVATION_OFFSETS: List<Duration> =
            listOf(2L, 5L, 10L, 20L, 30L).map(Duration::ofSeconds)
    }
}
