package dev.zuba.rivian.domain

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.testing.SchedulerClock
import dev.zuba.rivian.testing.r2
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The parts of a command that must survive a slow request, a caller that goes away, and the
 * process being killed. In every case: at most one request, and only reads afterwards.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommandObservationTest {

    private class Repo(private val clock: Clock, var snapshot: VehicleSnapshot) : VehicleRepository {
        val sent = ArrayList<VehicleAction>()
        var reads = 0
        var result: SendResult = SendResult.Accepted
        var sendTakes: Duration = Duration.ZERO
        var onSend: (VehicleAction) -> Unit = {}
        /** What the marker store held at the moment the request went out. */
        var markerAtSend: PendingObservation? = null
        var store: ObservationStore? = null

        private val flow = MutableStateFlow(VehicleData())
        override val data: StateFlow<VehicleData> = flow
        override suspend fun cached(): VehicleData = flow.value

        override suspend fun refresh(): VehicleData {
            reads++
            return VehicleData(SetupState.CONFIGURED, snapshot, clock.instant(), null).also { flow.value = it }
        }

        override suspend fun send(action: VehicleAction): SendResult {
            sent += action
            markerAtSend = store?.load()
            delay(sendTakes.toMillis())
            onSend(action)
            return result
        }
    }

    private class Rig(scope: TestScope, snapshot: VehicleSnapshot = r2(lock = LockState.UNLOCKED)) {
        val clock = SchedulerClock(scope.testScheduler)
        val repo = Repo(clock, snapshot)
        val store = ObservationStore.InMemory().also { repo.store = it }
        var kept = 0
        private val background = scope.backgroundScope
        private var process: Job? = null

        /** A coordinator as a freshly started process would build it, over the same storage. */
        fun coordinator(): CommandCoordinator {
            val job = Job(background.coroutineContext[Job]).also { process = it }
            return CommandCoordinator(repo, { true }, clock, CoroutineScope(background.coroutineContext + job), observations = store, keeper = { kept++ })
        }

        /** The process dies: everything in memory and every running coroutine is gone. */
        fun kill() { process?.cancel() }
    }

    @Test fun `the marker exists before the request goes out and is gone once the result is seen`() = runTest {
        val rig = Rig(this)
        rig.repo.onSend = { rig.repo.snapshot = r2(lock = LockState.LOCKED) }
        val coordinator = rig.coordinator()

        coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)

        assertThat(rig.repo.markerAtSend?.action).isEqualTo(VehicleAction.LOCK)
        assertThat(rig.store.load()).isNotNull()
        assertThat(rig.kept).isEqualTo(1)

        advanceTimeBy(2_001)
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
        assertThat(rig.store.load()).isNull()
        assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `a refused or unsent request leaves no marker and nothing to wait for`() = runTest {
        for (result in listOf(SendResult.Rejected("Not parked"), SendResult.Offline)) {
            val rig = Rig(this)
            rig.repo.result = result
            val coordinator = rig.coordinator()

            val outcome = coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)

            assertThat(outcome).isEqualTo(PressOutcome.NotSent(result))
            assertThat(rig.store.load()).isNull()
            // The keep-alive was asked for before the answer was known. It finds nothing to do.
            assertThat(rig.kept).isEqualTo(1)
            val readsAfterPress = rig.repo.reads
            coordinator.awaitObservation()
            advanceTimeBy(60_000)
            // No follow-up reads either: there is nothing to look for.
            assertThat(rig.repo.reads).isEqualTo(readsAfterPress)
            assertThat(rig.repo.sent).hasSize(1)
        }
    }

    @Test fun `a timeout clears the marker and never becomes another request`() = runTest {
        val rig = Rig(this)
        val coordinator = rig.coordinator()
        coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)

        advanceTimeBy(29_999)
        assertThat(coordinator.status.value).isInstanceOf(CommandStatus.Pending::class.java)
        advanceTimeBy(2)

        assertThat(coordinator.status.value).isEqualTo(CommandStatus.NotConfirmed(VehicleAction.LOCK))
        // The fresh read for the press, then one each at 2, 5, 10, 20 and 30 s.
        assertThat(rig.repo.reads).isEqualTo(6)
        assertThat(rig.store.load()).isNull()
        assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `after a restart the follow-up reads resume and nothing is sent again`() = runTest {
        val rig = Rig(this)
        rig.coordinator().press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)
        advanceTimeBy(3_000) // the read at 2 s saw no change; then the process dies
        rig.kill()
        rig.repo.sent.clear()
        val readsBefore = rig.repo.reads

        // A new process: nothing in memory, only the stored marker.
        val restarted = rig.coordinator()
        assertThat(restarted.status.value).isEqualTo(CommandStatus.Idle)
        restarted.resumeObservation()
        assertThat(restarted.status.value).isInstanceOf(CommandStatus.Pending::class.java)

        rig.repo.snapshot = r2(lock = LockState.LOCKED)
        advanceTimeBy(2_001) // the read due at 5 s
        assertThat(restarted.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
        assertThat(rig.repo.reads).isGreaterThan(readsBefore)
        assertThat(rig.repo.sent).isEmpty()
        assertThat(rig.store.load()).isNull()
    }

    @Test fun `a marker found long afterwards costs one read and still sends nothing`() = runTest {
        val rig = Rig(this)
        rig.coordinator().press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)
        advanceTimeBy(1_000)
        rig.kill()
        rig.repo.sent.clear()
        advanceTimeBy(Duration.ofHours(9).toMillis())
        val readsBefore = rig.repo.reads

        val restarted = rig.coordinator()
        restarted.awaitObservation()

        assertThat(rig.repo.reads - readsBefore).isEqualTo(1)
        assertThat(restarted.status.value).isEqualTo(CommandStatus.NotConfirmed(VehicleAction.LOCK))
        assertThat(rig.repo.sent).isEmpty()
        assertThat(rig.store.load()).isNull()
    }

    @Test fun `resuming is harmless with no marker and when repeated`() = runTest {
        val rig = Rig(this)
        val coordinator = rig.coordinator()
        repeat(3) { coordinator.resumeObservation() }
        coordinator.awaitObservation()
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Idle)
        assertThat(rig.repo.reads).isEqualTo(0)
        assertThat(rig.repo.sent).isEmpty()
    }

    @Test fun `a press in a new process is blocked while earlier follow-up reads are still owed`() = runTest {
        val rig = Rig(this)
        rig.coordinator().press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)
        advanceTimeBy(1_000)
        rig.kill()
        rig.repo.sent.clear()

        // The new process is asked to press before anything else has touched the coordinator.
        val restarted = rig.coordinator()
        val outcome = restarted.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)

        assertThat(outcome).isEqualTo(PressOutcome.Blocked(BlockReason.BUSY))
        assertThat(rig.repo.sent).isEmpty()
    }

    @Test fun `a slow request does not shorten the watch for its result`() = runTest {
        // A sleeping vehicle: Home Assistant answers only after the car has woken.
        val rig = Rig(this)
        rig.repo.sendTakes = Duration.ofSeconds(35)
        val coordinator = rig.coordinator()

        val press = launch { coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
        advanceTimeBy(34_999)
        // Still waiting for the answer, well past every read time counted from the press.
        assertThat(coordinator.status.value).isInstanceOf(CommandStatus.Pending::class.java)
        assertThat(rig.repo.reads).isEqualTo(1) // only the fresh read for the press
        val pressedAt = rig.store.load()!!.dispatchedAt

        advanceTimeBy(2) // the answer arrives
        assertThat(press.isCompleted).isTrue()
        assertThat(rig.store.load()!!.dispatchedAt).isEqualTo(pressedAt.plusSeconds(35))

        // The reads start over from the answer: 2 s and 5 s after it, not "all overdue".
        advanceTimeBy(2_000)
        assertThat(rig.repo.reads).isEqualTo(2)
        rig.repo.snapshot = r2(lock = LockState.LOCKED)
        advanceTimeBy(3_000)
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
        assertThat(rig.repo.reads).isEqualTo(3)
        assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `a slow request that is never confirmed gives up 30 s after its answer and sends nothing more`() = runTest {
        for (result in listOf(SendResult.Accepted, SendResult.Ambiguous)) {
            val rig = Rig(this)
            rig.repo.sendTakes = Duration.ofSeconds(45)
            rig.repo.result = result
            val coordinator = rig.coordinator()

            launch { coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
            advanceTimeBy(45_000 + 29_999)
            assertThat(coordinator.status.value).isInstanceOf(CommandStatus.Pending::class.java)
            advanceTimeBy(2)

            assertThat(coordinator.status.value).isEqualTo(CommandStatus.NotConfirmed(VehicleAction.LOCK))
            assertThat(rig.store.load()).isNull()
            assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
        }
    }

    @Test fun `the keep-alive waits through a slow request and its follow-up reads, and only reads`() = runTest {
        val rig = Rig(this)
        rig.repo.sendTakes = Duration.ofSeconds(35)
        rig.repo.onSend = { rig.repo.snapshot = r2(lock = LockState.LOCKED) }
        val coordinator = rig.coordinator()

        launch { coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
        runCurrent()
        // Asked for before the answer, so the app is held while the car wakes.
        assertThat(rig.kept).isEqualTo(1)
        val keepAlive = launch { coordinator.awaitObservation() }

        advanceTimeBy(34_999)
        assertThat(keepAlive.isActive).isTrue() // the request has not been answered yet
        advanceTimeBy(1_000)
        assertThat(keepAlive.isActive).isTrue() // answered; the read at 2 s is still owed
        advanceTimeBy(2_000)
        assertThat(keepAlive.isCompleted).isTrue()
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
        assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `a process killed while the request is unanswered resumes with reads and never asks again`() = runTest {
        val rig = Rig(this)
        rig.repo.sendTakes = Duration.ofSeconds(35)
        val first = rig.coordinator()
        launch { first.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
        advanceTimeBy(5_000)
        assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
        rig.kill() // mid-request: nobody knows whether Home Assistant got it
        rig.repo.sent.clear()
        val readsBefore = rig.repo.reads

        // The car did act in the meantime.
        rig.repo.snapshot = r2(lock = LockState.LOCKED)
        val restarted = rig.coordinator()
        restarted.awaitObservation()

        assertThat(restarted.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
        assertThat(rig.repo.reads).isGreaterThan(readsBefore)
        assertThat(rig.repo.sent).isEmpty()
        assertThat(rig.store.load()).isNull()
    }

    @Test fun `a caller that goes away mid-press does not cut the request short or repeat it`() = runTest {
        val rig = Rig(this)
        rig.repo.sendTakes = Duration.ofSeconds(3)
        rig.repo.onSend = { rig.repo.snapshot = r2(lock = LockState.LOCKED) }
        val coordinator = rig.coordinator()

        // A tile request that stops waiting after one second.
        val caller = launch { coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false) }
        advanceTimeBy(1_000)
        caller.cancel()
        advanceTimeBy(10_000)

        assertThat(rig.repo.sent).containsExactly(VehicleAction.LOCK)
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.LOCK))
    }

    @Test fun `reset forgets the marker so a new server never inherits it`() = runTest {
        val rig = Rig(this)
        val coordinator = rig.coordinator()
        coordinator.press(ControlId.LOCK, VehicleAction.LOCK, confirmed = false)
        assertThat(rig.store.load()).isNotNull()

        coordinator.reset()
        runCurrent()

        assertThat(rig.store.load()).isNull()
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Idle)
        val reads = rig.repo.reads
        advanceTimeBy(60_000)
        assertThat(rig.repo.reads).isEqualTo(reads)
        assertThat(rig.repo.sent).hasSize(1)
    }
}
