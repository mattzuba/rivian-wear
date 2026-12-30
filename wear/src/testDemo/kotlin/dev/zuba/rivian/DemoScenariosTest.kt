package dev.zuba.rivian

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoScenarios
import dev.zuba.rivian.demo.DemoSettings
import dev.zuba.rivian.demo.DemoSignIn
import dev.zuba.rivian.demo.InMemoryDemoSettingsStore
import dev.zuba.rivian.domain.BodyShape
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.SignInResult
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.testing.SchedulerClock
import dev.zuba.rivian.testing.UTC_FORMATTER
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DemoScenariosTest {

    private suspend fun TestScope.view(id: String): VehicleViewState {
        val clock = SchedulerClock(testScheduler)
        val backend = DemoBackend(clock, InMemoryDemoSettingsStore(DemoSettings(scenarioId = id, server = DemoBackend.DEMO_SERVER)))
        return ViewStateReducer.reduce(backend.cached(), CommandStatus.Idle, clock.instant(), true, UTC_FORMATTER)
    }

    private fun VehicleViewState.offered(): Set<VehicleAction> = controls.mapNotNull { it.press.actionOrNull }.toSet()

    @Test fun `every scenario renders through the one shared reducer`() = runTest {
        assertThat(DemoScenarios.all.map { it.id }).containsNoDuplicates()
        for (scenario in DemoScenarios.all) {
            val state = view(scenario.id)
            assertWithMessage(scenario.id).that(state.headline).isNotEmpty()
            assertWithMessage(scenario.id).that(state.contentDescription).isNotEmpty()
            assertWithMessage(scenario.id).that(state.controls.map { it.id }).containsNoDuplicates()
            // The Details list keys its rows by these labels; a repeated key would crash it.
            assertWithMessage(scenario.id).that(state.details.map { it.label }).containsNoDuplicates()
            assertWithMessage(scenario.id).that(state.tileControls.size).isAtMost(2)
            for (control in state.controls) assertWithMessage(scenario.id).that(control.contentDescription).isNotEmpty()
        }
    }

    @Test fun `the demo covers every fixture the build plan asks for`() {
        val ids = DemoScenarios.all.map { it.id }
        assertThat(ids).containsAtLeast(
            "r2_parked_hot", "r2_charging", "r2_plugged_idle", "r2_unlocked", "stale_vehicle", "ha_offline",
            "not_configured", "partial_missing", "not_confirmed",
            "batt_0", "batt_50", "batt_80", "batt_100", "batt_missing",
            "lift_opening", "lift_open", "lift_closing", "lift_unsupported",
            "frunk_opening", "frunk_open",
            "r1t_gen1", "r1t_gen2", "r1s_gen1", "r1s_gen2", "telemetry_only",
        )
    }

    @Test fun `R1T offers only drop tailgate at the rear, with no year gate`() = runTest {
        for (id in listOf("r1t_gen1", "r1t_gen2")) {
            val state = view(id)
            val rear = state.controls.first { it.id == ControlId.REAR }
            assertThat(rear.name).isEqualTo("Tailgate")
            assertThat(rear.press.actionOrNull).isEqualTo(VehicleAction.TAILGATE_DROP)
            assertThat(state.offered()).containsNoneOf(VehicleAction.LIFTGATE_OPEN, VehicleAction.LIFTGATE_CLOSE)
        }
        assertThat(view("r1t_tailgate_open").controls.first { it.id == ControlId.REAR }.press).isEqualTo(Press.None)
    }

    @Test fun `R1S and R2 offer only liftgate directions at the rear, with no year gate`() = runTest {
        for (id in listOf("r1s_gen1", "r1s_gen2", "r2_parked_hot")) {
            val state = view(id)
            val rear = state.controls.first { it.id == ControlId.REAR }
            assertThat(rear.name).isEqualTo("Liftgate")
            assertThat(rear.press.actionOrNull).isEqualTo(VehicleAction.LIFTGATE_OPEN)
            assertThat(state.offered()).doesNotContain(VehicleAction.TAILGATE_DROP)
        }
        assertThat(view("lift_open").controls.first { it.id == ControlId.REAR }.press.actionOrNull).isEqualTo(VehicleAction.LIFTGATE_CLOSE)
        assertThat(view("lift_opening").controls.first { it.id == ControlId.REAR }.busy).isTrue()
        assertThat(view("lift_unsupported").controls.first { it.id == ControlId.REAR }.press).isEqualTo(Press.None)
    }

    @Test fun `earlier and later generations of a model behave identically`() = runTest {
        fun VehicleViewState.shape() = controls.map { Triple(it.id, it.name, it.press.actionOrNull) }
        assertThat(view("r1t_gen1").shape()).isEqualTo(view("r1t_gen2").shape())
        assertThat(view("r1s_gen1").shape()).isEqualTo(view("r1s_gen2").shape())
    }

    @Test fun `an unrecognized vehicle is read only but still useful`() = runTest {
        val state = view("telemetry_only")
        assertThat(state.headline).isEqualTo("64% · 190 mi")
        assertThat(state.offered()).isEmpty()
        assertThat(state.status.text).isEqualTo("Locked")
    }

    @Test fun `the tire scenarios cover each thing the button can say, and every model has tires`() = runTest {
        suspend fun summary(id: String) = view(id).tires?.summary
        for (id in listOf("r2_parked_hot", "r1s_gen1", "r1t_gen1", "tires_bar")) assertWithMessage(id).that(summary(id)).isEqualTo("All OK")
        assertThat(summary("tires_warning")).isEqualTo("Rear left · Check now")
        assertThat(summary("tires_puncture")).isEqualTo("Front right · Puncture")
        assertThat(view("tires_bar").tires!!.title).isEqualTo("Tires · bar")
        assertThat(view("tires_none").tires).isNull()
        assertThat(view("telemetry_only").tires).isNull()
        assertThat(view("r1t_gen1").tires!!.body).isEqualTo(BodyShape.PICKUP)
        assertThat(view("r1s_gen1").tires!!.body).isEqualTo(BodyShape.SUV)
    }

    @Test fun `the door scenarios cover each thing the button can say, and every model has doors`() = runTest {
        suspend fun summary(id: String) = view(id).doors?.summary
        for (id in listOf("r2_parked_hot", "r1s_gen1", "r1t_gen1")) assertWithMessage(id).that(summary(id)).isEqualTo("All closed")
        assertThat(summary("doors_one_open")).isEqualTo("Rear left open")
        assertThat(summary("doors_all_open")).isEqualTo("6 open")
        assertThat(summary("doors_one_missing")).isEqualTo("Some not reported")
        assertThat(view("doors_none").doors).isNull()
        assertThat(view("telemetry_only").doors).isNull()
        // Scenarios from before the screen existed show up on it as they are.
        assertThat(summary("lift_opening")).isEqualTo("Liftgate opening")
        assertThat(summary("lift_open")).isEqualTo("Liftgate open")
        assertThat(summary("lift_closing")).isEqualTo("Liftgate closing")
        assertThat(summary("frunk_opening")).isEqualTo("Frunk opening")
        assertThat(summary("frunk_open")).isEqualTo("Frunk open")
        assertThat(summary("r1t_tailgate_open")).isEqualTo("Tailgate open")
        assertThat(summary("partial_missing")).isEqualTo("Some not reported")
        assertThat(view("r1t_gen1").doors!!.body).isEqualTo(BodyShape.PICKUP)
        assertThat(view("r1s_gen1").doors!!.body).isEqualTo(BodyShape.SUV)
    }

    @Test fun `trouble scenarios offer no actions`() = runTest {
        for (id in listOf("stale_vehicle", "freshness_unknown", "ha_offline", "old_read", "auth_expired", "missing_package", "schema_newer", "not_configured")) {
            assertWithMessage(id).that(view(id).offered()).isEmpty()
        }
        // Unrecognized states offer nothing for the functions they affect.
        val odd = view("unexpected_values")
        assertThat(odd.offered()).containsExactly(
            VehicleAction.CLIMATE_START, VehicleAction.STEERING_HEAT_ON, VehicleAction.DRIVER_SEAT_HEAT_ON, VehicleAction.ALARM_ON,
        )
    }

    @Test fun `the open frunk is status only with manual-close guidance on the R2`() = runTest {
        val frunk = view("frunk_open").controls.first { it.id == ControlId.FRUNK }
        assertThat(frunk.press).isEqualTo(Press.None)
        assertThat(frunk.note).isEqualTo("Close manually")
    }

    @Test fun `simulated sign-in outcomes map to distinct results and never leave the process`() = runTest {
        val backend = DemoBackend(SchedulerClock(testScheduler), InMemoryDemoSettingsStore())
        assertThat(backend.cached().setup).isEqualTo(SetupState.NOT_CONFIGURED)
        assertThat(backend.server()).isNull()

        val expected = mapOf(
            DemoSignIn.PHONE_UNAVAILABLE to SignInResult.PhoneUnavailable,
            DemoSignIn.CANCELLED to SignInResult.Cancelled,
            DemoSignIn.EXPIRED to SignInResult.Expired,
        )
        for ((setting, result) in expected) {
            backend.setSignInOutcome(setting)
            assertThat(backend.signIn("https://ha.example.org")).isEqualTo(result)
            // A failed sign-in changes nothing: still not set up, no server stored.
            assertThat(backend.cached().setup).isEqualTo(SetupState.NOT_CONFIGURED)
            assertThat(backend.server()).isNull()
        }

        backend.setSignInOutcome(DemoSignIn.SUCCESS)
        val before = currentTime
        assertThat(backend.signIn("https://ha.example.org")).isEqualTo(SignInResult.Success)
        assertThat(currentTime - before).isEqualTo(2_500) // the hand-off is a simulated delay
        assertThat(backend.cached().setup).isEqualTo(SetupState.CONFIGURED)
        assertThat(backend.server()).isEqualTo("https://ha.example.org")

        backend.disconnect()
        assertThat(backend.cached().setup).isEqualTo(SetupState.NOT_CONFIGURED)
        assertThat(backend.cached().snapshot).isNull()
        assertThat(backend.server()).isNull()
        assertThat(backend.sentCommands.value).isEmpty()
    }

    @Test fun `signing in without the HA package is reported as signed in, not as a failed login`() = runTest {
        val backend = DemoBackend(SchedulerClock(testScheduler), InMemoryDemoSettingsStore())
        backend.setSignInOutcome(DemoSignIn.MISSING_PACKAGE)
        assertThat(backend.signIn("https://ha.example.org")).isEqualTo(SignInResult.SignedInMissingPackage)
        assertThat(backend.cached().setup).isEqualTo(SetupState.CONFIGURED)
        assertThat(backend.server()).isEqualTo("https://ha.example.org")
    }
}
