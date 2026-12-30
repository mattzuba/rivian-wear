package dev.zuba.rivian

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.domain.ControlId
import org.junit.Test

class NavHintTest {

    @Test fun `known destinations are recognized`() {
        assertThat(NavHint.parse("details", null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("setup", null)).isEqualTo(NavHint.Setup)
        assertThat(NavHint.parse("confirm", "LOCK")).isEqualTo(NavHint.Confirm(ControlId.LOCK))
    }

    @Test fun `anything unrecognized opens read only details`() {
        assertThat(NavHint.parse(null, null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("unlock", null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("confirm", null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("confirm", "unlock")).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("confirm", "frunk_close")).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("../../etc", "LOCK")).isEqualTo(NavHint.Details)
        // Screens that exist only inside the app cannot be named from outside it.
        assertThat(NavHint.parse("connectivity", null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("doors", null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("tires", null)).isEqualTo(NavHint.Details)
        assertThat(NavHint.parse("settings", null)).isEqualTo(NavHint.Details)
    }

    @Test fun `a hint can name a control but never an action`() {
        // The vocabulary is a screen plus, at most, which control to ask about.
        val hints: List<NavHint> = listOf(NavHint.Details, NavHint.Setup) + ControlId.entries.map { NavHint.Confirm(it) }
        assertThat(hints).hasSize(2 + ControlId.entries.size)
    }
}
