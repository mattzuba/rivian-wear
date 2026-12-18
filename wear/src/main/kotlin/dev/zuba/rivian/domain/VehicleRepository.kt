package dev.zuba.rivian.domain

import kotlinx.coroutines.flow.StateFlow

/**
 * The only door to vehicle data. Reads are safe to repeat; [send] is called exactly once
 * per explicit user decision and is never retried, queued or replayed by anyone.
 */
interface VehicleRepository {
    /** Cached state. Emits immediately and after every read. */
    val data: StateFlow<VehicleData>

    /** The cache, loaded from storage if this process has not read it yet. Never touches the network. */
    suspend fun cached(): VehicleData

    /** One read of the snapshot. Updates [data] and returns the new value. Never sends commands. */
    suspend fun refresh(): VehicleData

    /** Ask for one action. The caller must have already validated it against fresh state. */
    suspend fun send(action: VehicleAction): SendResult
}

/** Whether the watch itself is in a state where commands may be offered. */
fun interface DeviceSecurity {
    /** True only if the watch has a screen lock set and is currently unlocked. */
    fun isSecuredAndUnlocked(): Boolean
}
