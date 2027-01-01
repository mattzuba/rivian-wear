package dev.zuba.rivian

import android.app.Activity
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.StatusLine
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.testing.NOW
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.ui.DoorsContent
import dev.zuba.rivian.ui.MainActivity
import dev.zuba.rivian.ui.TiresContent
import java.time.Duration
import java.time.ZoneOffset
import java.util.SimpleTimeZone
import java.util.TimeZone
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** The status line on the app's own screens: two lines where the tile has two, and never the separator between them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusRowRenderTest : ScreenRenderTest() {

    private val sizes = listOf(192, 204, 228).flatMap { size -> listOf(1f, 1.3f).map { size to it } }

    /** Every word drawn on the screen, whether or not a screen reader gets to hear it. */
    private fun drawn(): List<String> = compose
        .onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    /** Checks that [status] is two centered lines under each other, clear of the round edge. */
    private fun assertStacked(status: StatusLine, where: String, sizeDp: Int, density: Float) {
        assertWithMessage("$where: lines").that(status.parts).hasSize(2)
        assertWithMessage("$where: separator").that(drawn().filter { "•" in it }).isEmpty()
        val (first, second) = status.parts.map { compose.onNodeWithText(it, useUnmergedTree = true).box(density) }
        assertWithMessage("$where: second line below the first").that(second.top).isAtLeast(first.bottom - 0.5f)
        assertWithMessage("$where: second line centered").that(second.center.x).isWithin(1f).of(sizeDp / 2f)
        for (line in listOf(first, second)) {
            // The middle band of the line, as for the tile: its box has empty font padding above and below.
            val letters = line.copy(top = line.top + line.height / 4, bottom = line.bottom - line.height / 4)
            assertWithMessage("$where: inside the screen").that(clearance(letters, sizeDp)).isAtLeast(1f)
        }
    }

    /** Opens Details on [id], does [before], and checks the screen with the status it then has. */
    private fun onDetails(id: String, sizeDp: Int, fontScale: Float, before: () -> Unit = {}, check: (Activity, StatusLine, Float) -> Unit) {
        screen(sizeDp, fontScale)
        runBlocking { backend.selectScenario(id) }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            settle()
            before()
            settle()
            lateinit var activity: Activity
            scenario.onActivity { activity = it }
            val container = context.container
            val state = ViewStateReducer.reduce(
                runBlocking { backend.cached() }, container.coordinator.status.value, container.clock.instant(), true, container.timeFormatter(),
            )
            check(activity, state.status, activity.resources.displayMetrics.density)
        }
        context.container.coordinator.reset()
    }

    /** A time zone in which charging that takes [minutes] from now ends at 10:08 PM, a wide time, whenever this runs. */
    private fun zoneForLateFinish(minutes: Int): TimeZone {
        val finish = context.container.clock.instant().plus(Duration.ofMinutes(minutes.toLong())).atZone(ZoneOffset.UTC)
        val ahead = Math.floorMod(22 * 60 + 8 - (finish.hour * 60 + finish.minute) + 720, 1440) - 720
        return SimpleTimeZone(ahead * 60_000, "GMT%s%02d:%02d".format(if (ahead < 0) "-" else "+", abs(ahead) / 60, abs(ahead) % 60))
    }

    private val ownZone = TimeZone.getDefault()

    @After fun restoreZone() = TimeZone.setDefault(ownZone)

    @Test fun `details stacks the charging status and says it in words`() {
        for ((sizeDp, fontScale) in sizes) onDetails("r2_charging", sizeDp, fontScale, before = {
            TimeZone.setDefault(zoneForLateFinish(minutes = checkNotNull(snapshot("r2_charging").chargeMinutesLeft)))
            // Reads again, so the screen is drawn in the new zone.
            runBlocking { context.container.coordinator.freshCheck() }
        }) { activity, status, density ->
            val where = "charging at $sizeDp dp, font x$fontScale"
            save(shot(activity), "details-status_charging_${sizeDp}dp_x$fontScale")
            assertThat(status.parts.first()).isEqualTo("Locked")
            assertThat(status.parts.last()).matches("12 kW · 10:0[89] PM")
            assertThat(status.spoken).startsWith("Locked. Charging at 12 kilowatts, done at ")
            // The words replace the figures for a screen reader: one thing to hear, not two.
            compose.onNodeWithContentDescription(status.spoken).assertExists()
            compose.onNode(hasText(status.parts.last())).assertDoesNotExist()
            assertStacked(status, where, sizeDp, density)
        }
    }

    @Test fun `details stacks what is open under the lock state and says both`() {
        for ((sizeDp, fontScale) in sizes) onDetails("frunk_open", sizeDp, fontScale) { activity, status, density ->
            save(shot(activity), "details-status_frunk-open_${sizeDp}dp_x$fontScale")
            assertThat(status).isEqualTo(StatusLine("Locked • Frunk open", spoken = "Locked. Frunk open"))
            assertStacked(status, "frunk open at $sizeDp dp, font x$fontScale", sizeDp, density)
            compose.onNodeWithContentDescription("Locked. Frunk open").assertExists()
            compose.onNodeWithContentDescription("Warning").assertDoesNotExist()
        }
    }

    @Test fun `details stacks the cabin temperature under the lock state and says it in words`() {
        for ((sizeDp, fontScale) in sizes) onDetails("r2_climate_on", sizeDp, fontScale) { activity, status, density ->
            save(shot(activity), "details-status_cabin_${sizeDp}dp_x$fontScale")
            assertThat(status).isEqualTo(StatusLine("Locked • Cabin 88° → 72°", spoken = "Locked. Cabin 88 degrees, target 72"))
            assertStacked(status, "cabin at $sizeDp dp, font x$fontScale", sizeDp, density)
            compose.onNodeWithContentDescription(status.spoken).assertExists()
            compose.onNode(hasText(status.parts.last())).assertDoesNotExist()
        }
    }

    @Test fun `details stacks a warning in two parts`() {
        for ((sizeDp, fontScale) in sizes) onDetails("not_confirmed", sizeDp, fontScale, before = {
            val container = context.container
            container.scope.launch { container.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
            // Past the last of the follow-up reads, each waited for in full because the real clock stands still.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
        }) { activity, status, density ->
            save(shot(activity), "details-status_not-confirmed_${sizeDp}dp_x$fontScale")
            assertThat(status).isEqualTo(StatusLine("Not confirmed • Check status", warning = true))
            assertStacked(status, "not confirmed at $sizeDp dp, font x$fontScale", sizeDp, density)
            // One thing for a screen reader, with both lines and the icon's own word.
            compose.onNode(hasText("Not confirmed") and hasText("Check status")).assertExists()
            compose.onNodeWithContentDescription("Warning").assertExists()
        }
    }

    @Test fun `the other screens stack a warning in two parts as well`() {
        val state: VehicleViewState = ViewStateReducer.reduce(
            VehicleData(SetupState.CONFIGURED, snapshot("doors_all_open"), lastReadAt = NOW),
            CommandStatus.NotConfirmed(VehicleAction.LOCK), NOW, true, UTC_FORMATTER,
        )
        for ((sizeDp, fontScale) in sizes) {
            val size = "at $sizeDp dp, font x$fontScale"
            onScreen({ DoorsContent(state) }, sizeDp, fontScale) { activity, density ->
                save(shot(activity), "doors-status_not-confirmed_${sizeDp}dp_x$fontScale")
                assertStacked(state.status, "doors $size", sizeDp, density)
            }
            onScreen({ TiresContent(state) }, sizeDp, fontScale) { _, density -> assertStacked(state.status, "tires $size", sizeDp, density) }
        }
    }
}
