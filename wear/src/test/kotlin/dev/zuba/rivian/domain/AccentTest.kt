package dev.zuba.rivian.domain

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.pow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Every accent must be readable where the tile and the app draw it. */
class AccentTest {

    private fun channel(value: Long): Double {
        val c = value / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    /** WCAG relative luminance of an opaque ARGB color. */
    private fun luminance(argb: Long): Double =
        0.2126 * channel(argb shr 16 and 0xFF) + 0.7152 * channel(argb shr 8 and 0xFF) + 0.0722 * channel(argb and 0xFF)

    private fun contrast(a: Long, b: Long): Double {
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test fun `the default is the amber the app has always used`() {
        assertThat(Accent.DEFAULT).isEqualTo(Accent.COMPASS_YELLOW)
        assertThat(Accent.DEFAULT.argb).isEqualTo(0xFFFFB300)
        assertThat(Accent.DEFAULT.onArgb).isEqualTo(0xFF1A1300)
    }

    @Test fun `every accent is opaque and reads as text on black`() {
        for (accent in Accent.entries) {
            assertWithMessage(accent.label).that(accent.argb ushr 24).isEqualTo(0xFF)
            assertWithMessage(accent.label).that(accent.onArgb ushr 24).isEqualTo(0xFF)
            assertWithMessage("${accent.label} on black").that(contrast(accent.argb, 0xFF000000)).isAtLeast(4.5)
        }
    }

    @Test fun `every accent stands out from the empty part of the battery ring`() {
        // The ring's track, TileColors.TRACK. A filled arc has to be told from an empty one at a glance.
        for (accent in Accent.entries) {
            assertWithMessage(accent.label).that(contrast(accent.argb, 0xFF3A3A38)).isAtLeast(3.0)
        }
    }

    @Test fun `an icon or label drawn on an accent is readable`() {
        for (accent in Accent.entries) {
            assertWithMessage(accent.label).that(contrast(accent.argb, accent.onArgb)).isAtLeast(4.5)
        }
    }

    @Test fun `names and colors are all different`() {
        assertThat(Accent.entries.map { it.label }).containsNoDuplicates()
        assertThat(Accent.entries.map { it.argb }).containsNoDuplicates()
    }

    @Test fun `a stored name is read back, and anything else is the default`() {
        for (accent in Accent.entries) assertThat(Accent.fromStored(accent.name)).isEqualTo(accent)
        for (other in listOf(null, "", "compass_yellow", "Rivian Blue", "MIDNIGHT", "0xFF000000")) {
            assertThat(Accent.fromStored(other)).isEqualTo(Accent.DEFAULT)
        }
    }

    @Test fun `the in-memory store starts at the default and keeps a change`() = runTest {
        val store = AccentStore.InMemory()
        assertThat(store.accent.first()).isEqualTo(Accent.DEFAULT)
        store.set(Accent.LIMESTONE)
        assertThat(store.accent.first()).isEqualTo(Accent.LIMESTONE)
    }
}
