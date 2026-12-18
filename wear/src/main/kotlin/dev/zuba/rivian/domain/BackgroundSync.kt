package dev.zuba.rivian.domain

/**
 * Optional periodic reads while a tile is installed. Only ever reads; it has no way to send a
 * command. The demo build uses [None].
 */
interface BackgroundSync {
    /** Whether Settings should offer the on/off switch at all. */
    val available: Boolean

    suspend fun isEnabled(): Boolean

    suspend fun setEnabled(enabled: Boolean)

    /** The system asked for our tile, so at least one is installed. Cheap; called on every render. */
    fun onTileActive()

    /** The last tile was removed from the carousel. */
    fun onTileRemoved()

    object None : BackgroundSync {
        override val available = false
        override suspend fun isEnabled() = false
        override suspend fun setEnabled(enabled: Boolean) = Unit
        override fun onTileActive() = Unit
        override fun onTileRemoved() = Unit
    }
}
