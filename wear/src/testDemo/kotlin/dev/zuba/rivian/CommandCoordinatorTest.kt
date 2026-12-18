package dev.zuba.rivian

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoSettings
import dev.zuba.rivian.demo.InMemoryDemoSettingsStore
import dev.zuba.rivian.domain.BlockReason
import dev.zuba.rivian.domain.CommandCoordinator
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.PressOutcome
import dev.zuba.rivian.domain.SendResult
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.testing.SchedulerClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandCoordinatorTest {

    private class Rig(scope: TestScope, scenario: String) {
        val clock = SchedulerClock(scope.testScheduler)
        val backend = DemoBackend(clock, InMemoryDemoSettingsStore(DemoSettings(scenarioId = scenario, server = DemoBackend.DEMO_SERVER)))
        val coordinator = CommandCoordinator(backend, backend, clock, scope.backgroundScope)
        val sent get() = backend.sentCommands.value
        val status get() = coordinator.status.value
    }

    @Test fun `one press sends exactly one request and success comes from a later read`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val outcome = rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)

        assertThat(outcome).isEqualTo(PressOutcome.Dispatched(VehicleAction.LOCK))
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
        // Accepted by Home Assistant is not proof: still pending.
        assertThat(rig.status).isInstanceOf(CommandStatus.Pending::class.java)

        advanceTimeBy(2_001) // read at 2 s: still locking
        assertThat(rig.status).isInstanceOf(CommandStatus.Pending::class.java)
        assertThat(rig.backend.data.value.snapshot!!.lockState).isEqualTo(LockState.LOCKING)

        advanceTimeBy(3_000) // read at 5 s: locked
        assertThat(rig.status).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
        assertThat(rig.backend.data.value.snapshot!!.lockState).isEqualTo(LockState.LOCKED)

        advanceTimeBy(60_000)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `motion alone is not success`() = runTest {
        val rig = Rig(this, "r2_parked_hot")
        rig.coordinator.press(ControlId.REAR, VehicleAction.LIFTGATE_OPEN, confirmed = true)
        advanceTimeBy(5_001) // reads at 2 s and 5 s both see "opening"
        assertThat(rig.status).isInstanceOf(CommandStatus.Pending::class.java)
        advanceTimeBy(5_000) // read at 10 s sees "open"
        assertThat(rig.status).isEqualTo(CommandStatus.Observed(VehicleAction.LIFTGATE_OPEN))
    }

    @Test fun `a timeout becomes not confirmed and never a second command`() = runTest {
        val rig = Rig(this, "not_confirmed")
        rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)
        advanceTimeBy(29_999)
        assertThat(rig.status).isInstanceOf(CommandStatus.Pending::class.java)
        advanceTimeBy(2)
        assertThat(rig.status).isEqualTo(CommandStatus.NotConfirmed(VehicleAction.LOCK))
        advanceTimeBy(600_000)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `further presses are blocked while pending and while unconfirmed`() = runTest {
        val rig = Rig(this, "not_confirmed")
        rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)
        assertThat(rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.BUSY))
        assertThat(rig.coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.BUSY))

        advanceTimeBy(30_001)
        assertThat(rig.status).isEqualTo(CommandStatus.NotConfirmed(VehicleAction.LOCK))
        assertThat(rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.BUSY))
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)

        // Only an explicit fresh check clears "not confirmed".
        rig.coordinator.freshCheck()
        assertThat(rig.status).isEqualTo(CommandStatus.Idle)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `two presses racing each other send one request`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val first = async { rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
        val second = async { rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
        runCurrent()
        val outcomes = listOf(first.await(), second.await())
        assertThat(outcomes.count { it is PressOutcome.Dispatched }).isEqualTo(1)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `if the state changed since the button was drawn nothing is sent`() = runTest {
        // The user saw "Start climate", but climate is already running by the time they tap.
        val rig = Rig(this, "r2_climate_on")
        val outcome = rig.coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)
        assertThat(outcome).isEqualTo(PressOutcome.StateChanged)
        assertThat(rig.sent).isEmpty()
        assertThat(rig.status).isEqualTo(CommandStatus.Idle)
    }

    @Test fun `the opposite action is never substituted`() = runTest {
        val rig = Rig(this, "r2_parked_hot") // locked
        val outcome = rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = true)
        assertThat(outcome).isEqualTo(PressOutcome.StateChanged)
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `sounding the alarm needs an explicit confirmation and stopping it does not`() = runTest {
        val rig = Rig(this, "r2_parked_hot")
        assertThat(rig.coordinator.press(ControlId.ALARM, VehicleAction.ALARM_ON, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.NEEDS_CONFIRMATION))
        assertThat(rig.sent).isEmpty()
        // The alarm is not sounding, so "off" is not what the control offers: nothing is sent.
        assertThat(rig.coordinator.press(ControlId.ALARM, VehicleAction.ALARM_OFF, confirmed = true)).isEqualTo(PressOutcome.StateChanged)
        assertThat(rig.sent).isEmpty()
        assertThat(rig.coordinator.press(ControlId.ALARM, VehicleAction.ALARM_ON, confirmed = true))
            .isEqualTo(PressOutcome.Dispatched(VehicleAction.ALARM_ON))
        assertThat(rig.sent).containsExactly(VehicleAction.ALARM_ON)
    }

    @Test fun `wheel and seat heat send their own action once and are confirmed by a read`() = runTest {
        for ((control, action) in listOf(ControlId.STEERING_HEAT to VehicleAction.STEERING_HEAT_ON, ControlId.SEAT_HEAT to VehicleAction.DRIVER_SEAT_HEAT_ON)) {
            val rig = Rig(this, "r2_parked_hot")
            assertThat(rig.coordinator.press(control, action, confirmed = false)).isEqualTo(PressOutcome.Dispatched(action))
            assertThat(rig.status).isInstanceOf(CommandStatus.Pending::class.java)
            advanceTimeBy(5_001) // the heat is on at 3 s; the read at 5 s sees it
            assertThat(rig.sent).containsExactly(action)
            assertThat(rig.status).isEqualTo(CommandStatus.Observed(action))
        }
    }

    @Test fun `unlock needs an explicit confirmation`() = runTest {
        val rig = Rig(this, "r2_parked_hot")
        assertThat(rig.coordinator.press(ControlId.LOCK, VehicleAction.UNLOCK, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.NEEDS_CONFIRMATION))
        assertThat(rig.sent).isEmpty()
        assertThat(rig.coordinator.press(ControlId.LOCK, VehicleAction.UNLOCK, confirmed = true))
            .isEqualTo(PressOutcome.Dispatched(VehicleAction.UNLOCK))
        assertThat(rig.sent).containsExactly(VehicleAction.UNLOCK)
    }

    @Test fun `a locked or unsecured watch cannot send anything`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        rig.backend.setWatchSecure(false)
        assertThat(rig.coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.DEVICE_NOT_SECURE))
        assertThat(rig.coordinator.press(ControlId.LOCK, VehicleAction.UNLOCK, confirmed = true))
            .isEqualTo(PressOutcome.Blocked(BlockReason.DEVICE_NOT_SECURE))
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `stale, offline, expired and unknown-freshness data send nothing`() = runTest {
        for (scenario in listOf("stale_vehicle", "freshness_unknown", "ha_offline", "auth_expired", "missing_package", "schema_newer", "not_configured")) {
            val rig = Rig(this, scenario)
            for (action in VehicleAction.entries) {
                for (control in ControlId.entries) {
                    val outcome = rig.coordinator.press(control, action, confirmed = true)
                    assertThat(outcome).isEqualTo(PressOutcome.StateChanged)
                }
            }
            assertThat(rig.sent).isEmpty()
        }
    }

    @Test fun `a protected climate mode cannot be interrupted`() = runTest {
        val rig = Rig(this, "pet_comfort")
        assertThat(rig.coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_STOP, confirmed = true)).isEqualTo(PressOutcome.StateChanged)
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `the pretend Home Assistant rechecks state itself and rejects a wrong request`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        // Home Assistant's own guard is the last word, even if the watch thought the action was fine.
        val result = rig.backend.send(VehicleAction.UNLOCK)
        assertThat(result).isInstanceOf(SendResult.Rejected::class.java)
    }

    @Test fun `the frunk opens remotely, shows closed again only after a manual close, and can never be closed remotely`() = runTest {
        val rig = Rig(this, "r2_parked_hot")
        rig.coordinator.press(ControlId.FRUNK, VehicleAction.FRUNK_OPEN, confirmed = true)
        advanceTimeBy(5_001)
        assertThat(rig.status).isEqualTo(CommandStatus.Observed(VehicleAction.FRUNK_OPEN))

        // Open: every action on the frunk control is refused.
        for (action in VehicleAction.entries) {
            assertThat(rig.coordinator.press(ControlId.FRUNK, action, confirmed = true)).isEqualTo(PressOutcome.StateChanged)
        }
        assertThat(rig.sent).containsExactly(VehicleAction.FRUNK_OPEN)

        // Someone shuts it by hand; the next read restores the open action.
        rig.backend.closeFrunkByHand()
        rig.coordinator.freshCheck()
        assertThat(rig.coordinator.press(ControlId.FRUNK, VehicleAction.FRUNK_OPEN, confirmed = true))
            .isEqualTo(PressOutcome.Dispatched(VehicleAction.FRUNK_OPEN))

        // The rear liftgate still works in both directions on the same vehicle.
        advanceTimeBy(30_000)
        rig.coordinator.freshCheck()
        assertThat(rig.coordinator.press(ControlId.REAR, VehicleAction.LIFTGATE_OPEN, confirmed = true))
            .isEqualTo(PressOutcome.Dispatched(VehicleAction.LIFTGATE_OPEN))
        advanceTimeBy(30_000)
        rig.coordinator.freshCheck()
        assertThat(rig.coordinator.press(ControlId.REAR, VehicleAction.LIFTGATE_CLOSE, confirmed = true))
            .isEqualTo(PressOutcome.Dispatched(VehicleAction.LIFTGATE_CLOSE))
    }

    @Test fun `refreshing and observing never send anything`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        repeat(20) { rig.coordinator.freshCheck() }
        repeat(20) { rig.backend.refresh() }
        advanceTimeBy(3_600_000)
        assertThat(rig.sent).isEmpty()
    }
}
