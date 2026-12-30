package dev.zuba.rivian

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.ui.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Launches the real activity the way a tile, a launcher or another app could, and checks
 * that no combination of intents, repeats or recreation ever asks for a vehicle command.
 */
@RunWith(RobolectricTestRunner::class)
class MainActivityNavigationTest {

    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val backend get() = context.container.repository as DemoBackend

    private fun intent(dest: String?, control: String? = null, vararg extra: Pair<String, String>) =
        Intent(context, MainActivity::class.java).apply {
            if (dest != null) putExtra(NavHint.EXTRA_DEST, dest)
            if (control != null) putExtra(NavHint.EXTRA_CONTROL, control)
            extra.forEach { (key, value) -> putExtra(key, value) }
        }

    /**
     * Hands a new intent to the running activity, as the system does when the tile (or anything
     * else) starts it again. Calling startActivity would only record the intent in this test
     * environment, without the activity ever seeing it.
     */
    private fun deliver(activity: MainActivity, intent: Intent) =
        InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, intent)

    private fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idle() }

    @Test fun `opening, re-opening and recreating the app never sends a command`() {
        // Unlocked: Lock is a one-tap action, the easiest thing to trigger by accident.
        runBlocking { backend.selectScenario("r2_unlocked") }

        val intents = listOf(
            intent(null),
            intent("details"),
            intent("setup"),
            intent("confirm", ControlId.LOCK.name),
            intent("confirm", ControlId.REAR.name),
            intent("confirm", ControlId.FRUNK.name),
            intent("confirm", ControlId.CLIMATE.name),
            // Things an outside app might try: action names and extra keys the app does not define.
            intent("lock"),
            intent("unlock", "LOCK"),
            intent("confirm", "unlock"),
            intent("details", "LOCK", "command" to "lock", "action" to "unlock", "confirmed" to "true"),
            intent("frunk_close"),
            intent("connectivity"),
            intent("doors"),
            intent("tires"),
            intent("accent"),
            intent("settings"),
        )

        for (first in intents) {
            ActivityScenario.launch<MainActivity>(first).use { scenario ->
                settle()
                scenario.recreate()
                settle()
                for (next in intents) {
                    scenario.onActivity { deliver(it, next) }
                    settle()
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                settle()
            }
        }

        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `the confirmation screen for unlock sends nothing until its button is pressed`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("confirm", ControlId.LOCK.name)).use { scenario ->
            settle()
            repeat(3) {
                scenario.recreate()
                settle()
            }
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    // ---- Where the confirmation screen returns to ----

    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            compose.waitForIdle()
        }
        throw AssertionError("Timed out waiting for $what")
    }

    private fun finishing(scenario: ActivityScenario<MainActivity>): Boolean {
        var finishing = false
        scenario.onActivity { finishing = it.isFinishing }
        return finishing
    }

    @Test fun `confirming an unlock opened from the tile sends once and returns to the tile`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("confirm", ControlId.LOCK.name)).use { scenario ->
            compose.onNodeWithText("Unlock vehicle").performClick()
            // The app closes, which is what puts the tile back on screen.
            waitFor("the activity to finish") { finishing(scenario) }
        }
        assertThat(backend.sentCommands.value).containsExactly(VehicleAction.UNLOCK)
    }

    @Test fun `cancelling a confirmation opened from the tile returns to the tile and sends nothing`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("confirm", ControlId.LOCK.name)).use { scenario ->
            compose.onNodeWithText("Cancel").performClick()
            waitFor("the activity to finish") { finishing(scenario) }
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `a confirmation opened from details returns to details`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("details")).use { scenario ->
            compose.onNodeWithText("Vehicle · Locked").performScrollTo().performClick()
            compose.onNodeWithText("Unlock vehicle").performClick()
            waitFor("details to return") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            assertThat(scenario.state).isEqualTo(Lifecycle.State.RESUMED)
            compose.onNodeWithText("Unlock vehicle").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).containsExactly(VehicleAction.UNLOCK)
    }

    /** Brings a row of the open list on screen. Rows far down a lazy list do not exist until then. */
    private fun scrollTo(text: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    @Test fun `connectivity opens from details, shows the links, and goes back to details`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("details")).use { scenario ->
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Connectivity")
            compose.onNodeWithText("Wi-Fi · Cellular").assertExists()
            compose.onNodeWithText("Connectivity").performClick()

            waitFor("the connectivity screen") { compose.onAllNodesWithText("Wi-Fi").fetchSemanticsNodes().isNotEmpty() }
            // Details is no longer on screen: its banner and its buttons are gone.
            compose.onNodeWithText("Demo data").assertDoesNotExist()
            compose.onNodeWithText("Settings").assertDoesNotExist()
            for (text in listOf("Connected", "Garage", "Good · -58 dBm", "5 GHz", "433 Mbps")) {
                scrollTo(text)
                compose.onNodeWithText(text).assertExists()
            }
            for (text in listOf("Cellular", "Demo Mobile", "LTE", "Fair · -97 dBm")) {
                scrollTo(text)
                compose.onNodeWithText(text).assertExists()
            }

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            // Details comes back where it was left, scrolled down to the button that led here.
            waitFor("details to return") { compose.onAllNodesWithText("Settings").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Network type").assertDoesNotExist()
            assertThat(scenario.state).isEqualTo(Lifecycle.State.RESUMED)
        }
        // Looking is all the screen does.
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `away from Wi-Fi the last network is not shown`() {
        runBlocking { backend.selectScenario("conn_cell_only") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Connectivity")
            compose.onNodeWithText("Cellular").assertExists()
            compose.onNodeWithText("Connectivity").performClick()
            waitFor("the connectivity screen") { compose.onAllNodesWithText("Not connected").fetchSemanticsNodes().isNotEmpty() }
            for (leftover in listOf("Garage", "5 GHz", "433 Mbps", "Good · -58 dBm")) compose.onNodeWithText(leftover).assertDoesNotExist()
            scrollTo("Excellent · -79 dBm")
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `with no connectivity reported details has no connectivity button`() {
        runBlocking { backend.selectScenario("conn_none") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            // Settings is the last row. With it on screen, the row above it would be too.
            scrollTo("Settings")
            compose.onNodeWithText("Refresh").assertExists()
            compose.onNodeWithText("Connectivity").assertDoesNotExist()
        }
    }

    @Test fun `an intent from outside cannot open the connectivity screen`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("connectivity")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            // Rows that exist only on the connectivity screen.
            compose.onNodeWithText("Network type").assertDoesNotExist()
            compose.onNodeWithText("Link speed").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `tires opens from details, shows four figures, and goes back to details`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("details")).use { scenario ->
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Tires")
            compose.onNodeWithText("All OK").assertExists()
            compose.onNodeWithText("Tires").performClick()

            waitFor("the tire screen") { compose.onAllNodesWithText("Tires · psi").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Demo data").assertDoesNotExist()
            compose.onNodeWithText("Settings").assertDoesNotExist()
            // One node per tire, spoken as one phrase.
            for (tire in listOf("Front left, 42 psi", "Front right, 42 psi", "Rear left, 43 psi", "Rear right, 43 psi")) {
                compose.onNodeWithContentDescription(tire).assertExists()
            }

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("details to return") { compose.onAllNodesWithText("All OK").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Tires · psi").assertDoesNotExist()
            compose.onNodeWithContentDescription("Front left, 42 psi").assertDoesNotExist()
            assertThat(scenario.state).isEqualTo(Lifecycle.State.RESUMED)
        }
        // Looking is all the screen does.
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `a warning from the vehicle is on the tires button and on the tire`() {
        runBlocking { backend.selectScenario("tires_puncture") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Tires")
            compose.onNodeWithText("Front right · Puncture").assertExists()
            compose.onNodeWithText("Tires").performClick()
            waitFor("the tire screen") { compose.onAllNodesWithText("Tires · psi").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Front right, 12 psi, puncture").assertExists()
            compose.onNodeWithContentDescription("Rear left, pressure not reported").assertExists()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `the tires button is right under the controls, before the detail rows`() {
        for ((id, lastControl) in listOf("r2_parked_hot" to "Alarm · Off", "tires_warning" to "Alarm · Off")) {
            runBlocking { backend.selectScenario(id) }
            ActivityScenario.launch<MainActivity>(intent("details")).use {
                waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
                scrollTo("Cabin")
                fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y
                assertThat(top("Tires")).isGreaterThan(top(lastControl))
                assertThat(top("Tires")).isLessThan(top("Cabin"))
            }
        }
    }

    @Test fun `the open tire screen says so when the vehicle stops reporting tires`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Tires")
            compose.onNodeWithText("Tires").performClick()
            waitFor("the tire screen") { compose.onAllNodesWithText("Tires · psi").fetchSemanticsNodes().isNotEmpty() }
            runBlocking { backend.selectScenario("tires_none") }
            waitFor("the note") { compose.onAllNodesWithText("Not reported").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Tires · psi").assertDoesNotExist()
            compose.onNodeWithContentDescription("Front left, 42 psi").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `with no tires reported details has no tires button`() {
        runBlocking { backend.selectScenario("tires_none") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            // The rows on both sides of its place are there, and it is not between them.
            scrollTo("Cabin")
            compose.onNodeWithText("Alarm · Off").assertExists()
            compose.onNodeWithText("Tires").assertDoesNotExist()
        }
    }

    @Test fun `an intent from outside cannot open the tire screen`() {
        runBlocking { backend.selectScenario("tires_warning") }
        ActivityScenario.launch<MainActivity>(intent("tires")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Tires · psi").assertDoesNotExist()
            compose.onNodeWithContentDescription("Rear left, 36 psi, check now").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    private val sixClosed = listOf(
        "Front left door, closed", "Front right door, closed", "Rear left door, closed", "Rear right door, closed", "Frunk, closed", "Liftgate, closed",
    )

    @Test fun `doors opens from details, shows six states, and goes back to details`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("details")).use { scenario ->
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Doors")
            compose.onNodeWithText("All closed").assertExists()
            compose.onNodeWithText("Doors").performClick()

            waitFor("the door screen") { compose.onAllNodesWithContentDescription(sixClosed[0]).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Demo data").assertDoesNotExist()
            compose.onNodeWithText("Settings").assertDoesNotExist()
            // One node for each, spoken as one phrase: its words are not read a second time.
            for (one in sixClosed) compose.onNodeWithContentDescription(one).assertExists()
            compose.onNodeWithText("Closed").assertDoesNotExist()
            // Nothing on the screen can be pressed.
            compose.onNode(hasClickAction()).assertDoesNotExist()

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("details to return") { compose.onAllNodesWithText("All closed").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(sixClosed[0]).assertDoesNotExist()
            assertThat(scenario.state).isEqualTo(Lifecycle.State.RESUMED)
        }
        // Looking is all the screen does.
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `what is open is on the doors button and on the door screen`() {
        runBlocking { backend.selectScenario("doors_all_open") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Doors")
            compose.onNodeWithText("6 open").assertExists()
            compose.onNodeWithText("Doors").performClick()
            waitFor("the door screen") { compose.onAllNodesWithContentDescription("Liftgate, open").fetchSemanticsNodes().isNotEmpty() }
            for (one in sixClosed) compose.onNodeWithContentDescription(one.replace("closed", "open")).assertExists()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `the doors button is under the controls and right before tires`() {
        runBlocking { backend.selectScenario("doors_one_open") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Tires")
            fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y
            assertThat(top("Doors")).isGreaterThan(top("Alarm · Off"))
            assertThat(top("Doors")).isLessThan(top("Tires"))
        }
    }

    @Test fun `the doors button comes after the note about the controls`() {
        runBlocking { backend.selectScenario("stale_vehicle") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Tires")
            fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y
            assertThat(top("Doors")).isGreaterThan(top("Controls are off until fresh vehicle data arrives."))
            assertThat(top("Doors")).isLessThan(top("Tires"))
        }
    }

    @Test fun `the open door screen says so when the vehicle stops reporting doors`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Doors")
            compose.onNodeWithText("Doors").performClick()
            waitFor("the door screen") { compose.onAllNodesWithContentDescription(sixClosed[0]).fetchSemanticsNodes().isNotEmpty() }
            runBlocking { backend.selectScenario("doors_none") }
            waitFor("the note") { compose.onAllNodesWithText("Not reported").fetchSemanticsNodes().isNotEmpty() }
            for (one in sixClosed) compose.onNodeWithContentDescription(one).assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `with no doors reported details has no doors button`() {
        runBlocking { backend.selectScenario("doors_none") }
        ActivityScenario.launch<MainActivity>(intent("details")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            // The rows on both sides of its place are there, and it is not between them.
            scrollTo("Tires")
            compose.onNodeWithText("Alarm · Off").assertExists()
            compose.onNodeWithText("Doors").assertDoesNotExist()
        }
    }

    @Test fun `an intent from outside cannot open the door screen`() {
        runBlocking { backend.selectScenario("doors_one_open") }
        ActivityScenario.launch<MainActivity>(intent("doors")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Rear left door, open").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }

    private fun storedAccent(): Accent = runBlocking { context.container.accents.accent.first() }

    @Test fun `the accent is chosen in settings, kept, and choosing it sends nothing`() {
        runBlocking { backend.selectScenario("r2_unlocked") }
        try {
            ActivityScenario.launch<MainActivity>(intent("details")).use { scenario ->
                waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
                scrollTo("Settings")
                compose.onNodeWithText("Settings").performClick()
                waitFor("settings") { compose.onAllNodesWithText("Server").fetchSemanticsNodes().isNotEmpty() }
                scrollTo("Accent color")
                // The row names the current choice.
                compose.onNodeWithText("Compass Yellow").assertExists()
                compose.onNodeWithText("Accent color").performClick()

                waitFor("the accent list") { compose.onAllNodesWithText("Red Canyon").fetchSemanticsNodes().isNotEmpty() }
                scrollTo("Rivian Blue")
                compose.onNodeWithText("Rivian Blue").performClick()
                waitFor("the choice to be stored") { storedAccent() == Accent.RIVIAN_BLUE }

                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor("settings to return") { compose.onAllNodesWithText("Accent color").fetchSemanticsNodes().isNotEmpty() }
                waitFor("the row to name the new choice") { compose.onAllNodesWithText("Rivian Blue").fetchSemanticsNodes().isNotEmpty() }

                // Still chosen after the activity is rebuilt.
                scenario.recreate()
                settle()
                assertThat(storedAccent()).isEqualTo(Accent.RIVIAN_BLUE)
            }
            // Lock is one tap away in this scenario; picking a color went nowhere near it.
            assertThat(backend.sentCommands.value).isEmpty()
        } finally {
            runBlocking { context.container.accents.set(Accent.DEFAULT) }
        }
    }

    @Test fun `an intent from outside cannot open the accent list`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("accent")).use {
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Accent color").assertDoesNotExist()
            compose.onNodeWithText("Red Canyon").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
        assertThat(storedAccent()).isEqualTo(Accent.DEFAULT)
    }

    @Test fun `after returning to the tile, opening the app again shows details, not the old confirmation`() {
        runBlocking { backend.selectScenario("r2_parked_hot") }
        ActivityScenario.launch<MainActivity>(intent("confirm", ControlId.LOCK.name)).use { scenario ->
            // A details hint arrives while the stand-alone confirmation is showing.
            scenario.onActivity { deliver(it, intent("details")) }
            waitFor("details") { compose.onAllNodesWithText("Demo data").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Unlock vehicle").assertDoesNotExist()
        }
        assertThat(backend.sentCommands.value).isEmpty()
    }
}
