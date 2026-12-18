package dev.zuba.rivian.domain

import java.time.Instant

/**
 * The watch's own switch for vehicle controls. It is off until the user turns it on, and it
 * is separate from Home Assistant's `allowed_actions`: an action needs both.
 */
interface CommandSwitch {
    /** False when this build cannot send commands at all. Settings then shows no switch. */
    val available: Boolean

    suspend fun isEnabled(): Boolean

    suspend fun setEnabled(enabled: Boolean)

    object None : CommandSwitch {
        override val available = false
        override suspend fun isEnabled() = false
        override suspend fun setEnabled(enabled: Boolean) = Unit
    }
}

/**
 * A note that follow-up reads are owed for one request that was already made. It names what
 * to look for and since when: the moment the request went out, replaced by the moment it was
 * answered. It is not a command and nothing can be sent from it.
 */
data class PendingObservation(val action: VehicleAction, val dispatchedAt: Instant)

/** Keeps the [PendingObservation] across a process restart. */
interface ObservationStore {
    suspend fun load(): PendingObservation?
    suspend fun save(pending: PendingObservation)
    suspend fun clear()

    class InMemory : ObservationStore {
        @Volatile private var pending: PendingObservation? = null
        override suspend fun load(): PendingObservation? = pending
        override suspend fun save(pending: PendingObservation) { this.pending = pending }
        override suspend fun clear() { pending = null }
    }
}

/**
 * Asked, just before the one request goes out, to keep the app running until it is answered
 * and the follow-up reads finish, for example after a tile tap with no screen open. If the
 * request turns out to be refused there is nothing to wait for. Whatever it starts may only call
 * [CommandCoordinator.awaitObservation], which reads and never sends.
 */
fun interface ObservationKeeper {
    fun keepObserving()

    object None : ObservationKeeper {
        override fun keepObserving() = Unit
    }
}
