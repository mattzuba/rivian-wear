package dev.zuba.rivian

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.expression.VersionBuilders.VersionInfo
import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.data.DataStoreAccentStore
import dev.zuba.rivian.data.DataStoreTapTokenStore
import dev.zuba.rivian.data.InMemoryTapTokenStore
import dev.zuba.rivian.data.TapTokenStore
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoSettings
import dev.zuba.rivian.demo.InMemoryDemoSettingsStore
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.AccentStore
import dev.zuba.rivian.domain.CommandCoordinator
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.testing.SchedulerClock
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.tile.TileController
import dev.zuba.rivian.tile.TileModel
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The version a current watch reports. */
private val CURRENT_RENDERER: VersionInfo = VersionInfo.Builder().setMajor(1).setMinor(600).build()

/** A request from a current watch. The tests that care about the renderer name it themselves. */
private suspend fun TileController.onRequest(lastClickableId: String?): TileModel = onRequest(lastClickableId, CURRENT_RENDERER)

@OptIn(ExperimentalCoroutinesApi::class)
class TileControllerTest {

    @get:Rule val temp = TemporaryFolder()

    private class Rig(
        scope: TestScope,
        scenario: String,
        val tokens: TapTokenStore = InMemoryTapTokenStore(),
        val accents: AccentStore = AccentStore.InMemory(),
    ) {
        val clock = SchedulerClock(scope.testScheduler)
        val backend = DemoBackend(clock, InMemoryDemoSettingsStore(DemoSettings(scenarioId = scenario, server = DemoBackend.DEMO_SERVER)))
        val coordinator = CommandCoordinator(backend, backend, clock, scope.backgroundScope)
        val tile = TileController(backend, coordinator, backend, tokens, clock, accents) { UTC_FORMATTER }
        val sent get() = backend.sentCommands.value

        /** A second tile controller over the same stores, as after the tile process is recreated. */
        fun recreated(scope: TestScope): TileController =
            TileController(backend, CommandCoordinator(backend, backend, clock, scope.backgroundScope), backend, tokens, clock, accents) { UTC_FORMATTER }
    }

    @Test fun `swiping to the tile and redrawing it never sends or reads`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val firstRead = rig.tile.onRequest(null).state.lastReadText
        repeat(50) {
            advanceTimeBy(1_000)
            rig.tile.onRequest(null)
            rig.tile.onRequest("")
        }
        assertThat(rig.sent).isEmpty()
        // The last-read time did not move: plain redraws use the cache.
        assertThat(rig.tile.onRequest(null).state.lastReadText).isEqualTo(firstRead)
    }

    @Test fun `a fresh tap on a one-tap control sends exactly once`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val model = rig.tile.onRequest(null)
        val lockId = model.actionIds.getValue(ControlId.LOCK)

        val after = rig.tile.onRequest(lockId)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
        assertThat(after.state.status.text).isEqualTo("Locking…")
        // While it is in flight the redrawn tile offers no single-tap action at all.
        assertThat(after.actionIds).isEmpty()
    }

    @Test fun `the same click id delivered again does nothing`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val lockId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.tile.onRequest(lockId)
        repeat(10) { rig.tile.onRequest(lockId) }
        advanceTimeBy(60_000)
        repeat(10) { rig.tile.onRequest(lockId) }
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `an id from an earlier draw stops working once the tile is redrawn`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val oldId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.tile.onRequest(null) // redraw issues new IDs and revokes the old ones
        rig.tile.onRequest(oldId)
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `made-up, malformed and navigation ids never send`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        rig.tile.onRequest(null)
        for (id in listOf("a:", "a:deadbeef", "lock", "a:lock", "unlock", "details", "confirm-LOCK", "r:", "a:" + "0".repeat(32))) {
            rig.tile.onRequest(id)
        }
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `a restored click id does nothing after the process is recreated`() = runTest {
        val store = DataStoreTapTokenStore(
            PreferenceDataStoreFactory.create(scope = backgroundScope) { File(temp.root, "tokens.preferences_pb") }
        )
        val rig = Rig(this, "r2_unlocked", store)
        val lockId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.tile.onRequest(lockId)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)

        // New process, same persisted tokens, and the renderer hands back the old click ID.
        val recreated = rig.recreated(this)
        repeat(5) { recreated.onRequest(lockId) }
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    @Test fun `a tap still works when the process was stopped between drawing and tapping`() = runTest {
        val store = DataStoreTapTokenStore(
            PreferenceDataStoreFactory.create(scope = backgroundScope) { File(temp.root, "tokens.preferences_pb") }
        )
        val rig = Rig(this, "r2_unlocked", store)
        val lockId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.recreated(this).onRequest(lockId)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }

    // ---- Accent: appearance only ----

    @Test fun `the tile is drawn in the stored accent, and the default until one is chosen`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        assertThat(rig.tile.onRequest(null).accent).isEqualTo(Accent.COMPASS_YELLOW)
        rig.accents.set(Accent.RIVIAN_BLUE)
        assertThat(rig.tile.onRequest(null).accent).isEqualTo(Accent.RIVIAN_BLUE)
    }

    @Test fun `changing the accent sends nothing, reads nothing and changes no decision`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val before = rig.tile.onRequest(null)
        for (accent in Accent.entries) {
            rig.accents.set(accent)
            val model = rig.tile.onRequest(null)
            assertThat(model.accent).isEqualTo(accent)
            // The same state and the same one-tap controls, whatever the color.
            assertThat(model.state).isEqualTo(before.state)
            assertThat(model.actionIds.keys).isEqualTo(before.actionIds.keys)
        }
        assertThat(rig.sent).isEmpty()
        assertThat(rig.tile.onRequest(null).state.lastReadText).isEqualTo(before.state.lastReadText)
    }

    @Test fun `an id drawn before the accent changed is revoked by the redraw like any other`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val oldId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.accents.set(Accent.BOREALIS)
        rig.tile.onRequest(null)
        rig.tile.onRequest(oldId)
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `the accent survives a new process and an unknown stored value is the default`() = runTest {
        val file = File(temp.root, "appearance.preferences_pb")
        val data = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val store = DataStoreAccentStore(data)
        val rig = Rig(this, "r2_unlocked", accents = store)
        assertThat(rig.tile.onRequest(null).accent).isEqualTo(Accent.DEFAULT)

        store.set(Accent.RED_CANYON)
        // A second store and controller over the same file, as after the process is recreated.
        assertThat(DataStoreAccentStore(data).accent.first()).isEqualTo(Accent.RED_CANYON)
        assertThat(rig.recreated(this).onRequest(null).accent).isEqualTo(Accent.RED_CANYON)

        // A name this version does not know, as after a downgrade or a renamed entry.
        data.edit { it[stringPreferencesKey("accent")] = "QUICKSAND" }
        assertThat(rig.tile.onRequest(null).accent).isEqualTo(Accent.DEFAULT)
    }

    @Test fun `an accent file that cannot be read still draws the tile, in the default`() = runTest {
        val file = File(temp.root, "appearance.preferences_pb").apply { writeBytes(ByteArray(64) { 0x7F }) }
        val store = DataStoreAccentStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file })
        val rig = Rig(this, "r2_unlocked", accents = store)
        val model = rig.tile.onRequest(null)
        assertThat(model.accent).isEqualTo(Accent.DEFAULT)
        // The rest of the tile is all there: the one-tap lock is still offered.
        assertThat(model.actionIds.keys).contains(ControlId.LOCK)
        // Choosing a color then must not throw either, whether or not it can be kept.
        store.set(Accent.STORM_BLUE)
        assertThat(rig.sent).isEmpty()
    }

    // ---- The vehicle's name: appearance only ----

    @Test fun `the name is drawn only by a renderer that can draw it upright, and decides nothing`() = runTest {
        fun version(major: Int, minor: Int) = VersionInfo.Builder().setMajor(major).setMinor(minor).build()
        // What a request that leaves the version out reads as.
        val unstated = DeviceParameters.Builder().build().rendererSchemaVersion
        val rig = Rig(this, "r2_unlocked")
        val current = rig.tile.onRequest(null)
        assertThat(current.name).isEqualTo("Juniper")

        for (new in listOf(version(1, 300), version(1, 520), version(2, 0))) {
            assertThat(rig.tile.onRequest(null, new).name).isEqualTo("Juniper")
        }
        for (old in listOf(unstated, version(1, 0), version(1, 200), version(1, 299))) {
            val model = rig.tile.onRequest(null, old)
            assertThat(model.name).isNull()
            // Only the drawing differs: the same state, with the name for Details, and the same controls.
            assertThat(model.state).isEqualTo(current.state)
            assertThat(model.actionIds.keys).isEqualTo(current.actionIds.keys)
        }
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `the name stays on the stale fallback, and there is none without one or before setup`() = runTest {
        val model = Rig(this, "r2_unlocked").tile.onRequest(null)
        // One name serves both layouts of the timeline.
        assertThat(model.staleState!!.vehicleName).isEqualTo(model.name)
        for (scenario in listOf("name_none", "missing_package", "not_configured")) {
            assertThat(Rig(this, scenario).tile.onRequest(null).name).isNull()
        }
    }

    @Test fun `unlock and cargo actions are never single-tap on the tile`() = runTest {
        val rig = Rig(this, "r2_parked_hot") // locked, climate off
        val model = rig.tile.onRequest(null)
        val lock = model.state.tileControls.first { it.id == ControlId.LOCK }
        assertThat(lock.press).isInstanceOf(Press.Confirm::class.java)
        assertThat(model.actionIds.keys).containsExactly(ControlId.CLIMATE)
    }

    @Test fun `a tap on a button that no longer applies sends nothing and redraws current state`() = runTest {
        // Drawn while unlocked; someone locks the car elsewhere before the tap lands.
        val rig = Rig(this, "r2_unlocked")
        val lockId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.backend.selectScenario("r2_parked_hot")

        val after = rig.tile.onRequest(lockId)
        assertThat(rig.sent).isEmpty()
        val lock = after.state.tileControls.first { it.id == ControlId.LOCK }
        assertThat(lock.stateLabel).isEqualTo("Locked")
        // It now offers Unlock, which needs its own deliberate confirmation.
        assertThat(lock.press.actionOrNull).isEqualTo(VehicleAction.UNLOCK)
        assertThat(after.actionIds).doesNotContainKey(ControlId.LOCK)
    }

    @Test fun `tap ids expire when the data they were drawn from goes stale`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val model = rig.tile.onRequest(null)
        val lockId = model.actionIds.getValue(ControlId.LOCK)
        advanceTimeBy(30 * 60_000L)
        rig.tile.onRequest(lockId)
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `the stale fallback is prepared up front and carries no actions`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val model = rig.tile.onRequest(null)
        assertThat(model.state.staleAt).isNotNull()
        val stale = model.staleState!!
        assertThat(stale.status.text).isEqualTo("Not updated recently")
        assertThat(stale.tileControls.map { it.press }.distinct()).containsExactly(Press.None)
    }

    @Test fun `the footer refresh reads once per tap and never sends`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val model = rig.tile.onRequest(null)
        advanceTimeBy(5 * 60_000L)
        val refreshed = rig.tile.onRequest(model.refreshId)
        assertThat(refreshed.state.lastReadText).isEqualTo("4:17 PM")

        advanceTimeBy(5 * 60_000L)
        // Replaying the same refresh ID is ignored, so a redraw can never loop into more reads.
        assertThat(rig.tile.onRequest(model.refreshId).state.lastReadText).isEqualTo("4:17 PM")
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `the stale fallback tile can still refresh with one tap, but its old action ids are dead`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        val model = rig.tile.onRequest(null)
        val lockId = model.actionIds.getValue(ControlId.LOCK)
        advanceTimeBy(3 * 60 * 60_000L) // three hours later the watch is showing the stale fallback

        val refreshed = rig.tile.onRequest(model.refreshId)
        assertThat(refreshed.state.lastReadText).isEqualTo("7:12 PM")
        assertThat(refreshed.state.status.text).isEqualTo("Unlocked")
        rig.tile.onRequest(lockId)
        assertThat(rig.sent).isEmpty()
    }

    @Test fun `a locked watch gets a tile with no single-tap actions`() = runTest {
        val rig = Rig(this, "r2_unlocked")
        rig.backend.setWatchSecure(false)
        assertThat(rig.tile.onRequest(null).actionIds).isEmpty()
    }

    @Test fun `tile climate tap follows the ordinary interaction in the spec`() = runTest {
        val rig = Rig(this, "r2_parked_hot")
        val startId = rig.tile.onRequest(null).actionIds.getValue(ControlId.CLIMATE)
        assertThat(rig.tile.onRequest(startId).state.status.text).isEqualTo("Starting climate…")
        advanceTimeBy(5_001)
        assertThat(rig.coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.CLIMATE_START))
        val running = rig.tile.onRequest(null)
        val climate = running.state.tileControls.first { it.id == ControlId.CLIMATE }
        // Now that Home Assistant reports it running, the same button offers Stop, not Start.
        assertThat(climate.verb).isEqualTo("Stop")
        assertThat(rig.sent).containsExactly(VehicleAction.CLIMATE_START)
    }

    @Test fun `an unconfirmed tile command says so and blocks another attempt until a fresh check`() = runTest {
        val rig = Rig(this, "not_confirmed")
        val lockId = rig.tile.onRequest(null).actionIds.getValue(ControlId.LOCK)
        rig.tile.onRequest(lockId)
        advanceTimeBy(30_001)
        val unconfirmed = rig.tile.onRequest(null)
        assertThat(unconfirmed.state.status.text).isEqualTo("Not confirmed • Check status")
        assertThat(unconfirmed.actionIds).isEmpty()

        val checked = rig.tile.onRequest(unconfirmed.refreshId)
        assertThat(checked.actionIds).containsKey(ControlId.LOCK)
        assertThat(checked.state.tileControls.first { it.id == ControlId.LOCK }.stateLabel).isEqualTo("Unlocked")
        assertThat(rig.backend.data.value.snapshot!!.lockState).isEqualTo(LockState.UNLOCKED)
        assertThat(rig.sent).containsExactly(VehicleAction.LOCK)
    }
}
