package dev.zuba.rivian.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The one accent color: the battery ring, a control that is running, and the app's main
 * buttons. Warnings do not use it; they stay amber whatever is chosen here, so a blue or
 * green accent can never make a warning look like ordinary status.
 *
 * Named after Rivian paints. Rivian publishes no screen values for them, so each [argb] is
 * an approximation, lightened where the paint itself is too dark to read on black.
 * `AccentTest` holds every entry to the contrast the tile needs.
 *
 * The constant's name is what is stored: renaming one resets that choice to [DEFAULT].
 *
 * @param argb the accent itself, drawn on black
 * @param onArgb icons and text drawn on top of the accent
 */
enum class Accent(val label: String, val argb: Long, val onArgb: Long) {
    COMPASS_YELLOW("Compass Yellow", 0xFFFFB300, 0xFF1A1300),
    CALIFORNIA_DUNE("California Dune", 0xFFD2B48C, 0xFF15120E),
    RED_CANYON("Red Canyon", 0xFFE05A33, 0xFF160905),
    LAUNCH_GREEN("Launch Green", 0xFF8FA86A, 0xFF0E110B),
    FOREST_GREEN("Forest Green", 0xFF5FA777, 0xFF0A110C),
    CATALINA_COVE("Catalina Cove", 0xFF3FA9B8, 0xFF061112),
    RIVIAN_BLUE("Rivian Blue", 0xFF4A90D9, 0xFF070E16),
    STORM_BLUE("Storm Blue", 0xFF7F9BB3, 0xFF0D1012),
    BOREALIS("Borealis", 0xFFA088DC, 0xFF100E16),
    LIMESTONE("Limestone", 0xFFC6C9BB, 0xFF141413),
    ESKER_SILVER("Esker Silver", 0xFFB9BEC4, 0xFF121314),
    GLACIER_WHITE("Glacier White", 0xFFF4F3EE, 0xFF181818);

    companion object {
        /** The amber the app has always used. */
        val DEFAULT = COMPASS_YELLOW

        /** Anything not recognized, including nothing stored yet, is the default. */
        fun fromStored(name: String?): Accent = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** Where the chosen accent is kept. It is appearance only: no decision reads it. */
interface AccentStore {
    /** The stored choice, then every change. */
    val accent: Flow<Accent>

    suspend fun set(accent: Accent)

    class InMemory(initial: Accent = Accent.DEFAULT) : AccentStore {
        private val state = MutableStateFlow(initial)
        override val accent: Flow<Accent> = state
        override suspend fun set(accent: Accent) { state.value = accent }
    }
}
