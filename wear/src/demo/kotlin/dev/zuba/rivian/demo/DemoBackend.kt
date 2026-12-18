package dev.zuba.rivian.demo

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.HeatLevel
import dev.zuba.rivian.domain.DeviceSecurity
import dev.zuba.rivian.domain.DisconnectResult
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.ReadIssue
import dev.zuba.rivian.domain.SendResult
import dev.zuba.rivian.domain.ServerSession
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.SignInResult
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.VehicleRepository
import dev.zuba.rivian.domain.VehicleSnapshot
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the simulated phone hand-off should do next time sign-in is attempted. */
enum class DemoSignIn(val label: String) {
    SUCCESS("Succeeds"),
    MISSING_PACKAGE("Signed in, package missing"),
    PHONE_UNAVAILABLE("Phone disconnected"),
    CANCELLED("Cancelled on phone"),
    EXPIRED("Request expires"),
}

/** The few demo choices that should survive the process being stopped. */
data class DemoSettings(
    val scenarioId: String = DemoScenarios.NOT_CONFIGURED_ID,
    val server: String? = null,
    val signIn: DemoSignIn = DemoSignIn.SUCCESS,
    val watchSecure: Boolean = true,
)

interface DemoSettingsStore {
    suspend fun load(): DemoSettings
    suspend fun save(settings: DemoSettings)
}

class InMemoryDemoSettingsStore(private var settings: DemoSettings = DemoSettings()) : DemoSettingsStore {
    override suspend fun load(): DemoSettings = settings
    override suspend fun save(settings: DemoSettings) {
        this.settings = settings
    }
}

private val Context.demoDataStore by preferencesDataStore(name = "demo_settings")

class DataStoreDemoSettingsStore(context: Context) : DemoSettingsStore {
    private val store = context.applicationContext.demoDataStore

    override suspend fun load(): DemoSettings {
        val prefs = store.data.first()
        return DemoSettings(
            scenarioId = prefs[SCENARIO] ?: DemoScenarios.NOT_CONFIGURED_ID,
            server = prefs[SERVER],
            signIn = DemoSignIn.entries.firstOrNull { it.name == prefs[SIGN_IN] } ?: DemoSignIn.SUCCESS,
            watchSecure = prefs[WATCH_SECURE] ?: true,
        )
    }

    override suspend fun save(settings: DemoSettings) {
        store.edit { prefs ->
            prefs[SCENARIO] = settings.scenarioId
            if (settings.server != null) prefs[SERVER] = settings.server else prefs.remove(SERVER)
            prefs[SIGN_IN] = settings.signIn.name
            prefs[WATCH_SECURE] = settings.watchSecure
        }
    }

    private companion object {
        val SCENARIO = stringPreferencesKey("scenario")
        val SERVER = stringPreferencesKey("server")
        val SIGN_IN = stringPreferencesKey("sign_in")
        val WATCH_SECURE = booleanPreferencesKey("watch_secure")
    }
}

/**
 * A pretend Home Assistant and vehicle that live entirely in memory. It implements the same
 * interfaces the real backend will, and it has no way to reach a network: the demo build
 * does not even hold the INTERNET permission.
 *
 * Vehicle reactions are scheduled as timed changes and applied when the next read happens,
 * so behaviour depends only on the injected clock and is fully repeatable.
 */
class DemoBackend(
    private val clock: Clock,
    private val store: DemoSettingsStore,
    /** How long the simulated phone hand-off takes. */
    private val signInDelay: Duration = Duration.ofMillis(2500),
) : VehicleRepository, ServerSession, DeviceSecurity {

    private data class TimedChange(val at: Instant, val change: (VehicleSnapshot) -> VehicleSnapshot)

    private val mutex = Mutex()
    private var loaded = false
    private var settings = DemoSettings()
    private var scenario: DemoScenario = DemoScenarios.byId(DemoScenarios.NOT_CONFIGURED_ID)
    private var vehicle: VehicleSnapshot? = null
    private var pendingChanges: List<TimedChange> = emptyList()

    private val _data = MutableStateFlow(VehicleData())
    override val data: StateFlow<VehicleData> = _data.asStateFlow()

    private val _settingsFlow = MutableStateFlow(settings)
    val currentSettings: StateFlow<DemoSettings> = _settingsFlow.asStateFlow()

    /** Every command the demo has been asked to run, for tests and for the selector screen. */
    private val _sent = MutableStateFlow<List<VehicleAction>>(emptyList())
    val sentCommands: StateFlow<List<VehicleAction>> = _sent.asStateFlow()

    override fun isSecuredAndUnlocked(): Boolean = settings.watchSecure

    private suspend fun ensureLoaded() {
        if (loaded) return
        settings = store.load()
        _settingsFlow.value = settings
        applyScenario(DemoScenarios.byId(settings.scenarioId))
        loaded = true
    }

    /** Resets the pretend vehicle to the scenario's starting point. */
    private fun applyScenario(next: DemoScenario) {
        scenario = next
        pendingChanges = emptyList()
        vehicle = next.snapshot
        val now = clock.instant()
        _data.value = if (!next.configured) {
            VehicleData(setup = SetupState.NOT_CONFIGURED)
        } else {
            VehicleData(
                setup = SetupState.CONFIGURED,
                snapshot = next.snapshot?.withAllowed(),
                lastReadAt = if (next.snapshot != null) now.minus(next.readAge) else null,
                readIssue = next.readIssue,
            )
        }
    }

    private fun VehicleSnapshot.withAllowed(): VehicleSnapshot =
        copy(allowedActions = DemoGuards.allowed(this, scenario.blockedActions))

    private suspend fun updateSettings(transform: (DemoSettings) -> DemoSettings) {
        settings = transform(settings)
        _settingsFlow.value = settings
        store.save(settings)
    }

    // ---- VehicleRepository ----

    override suspend fun cached(): VehicleData = mutex.withLock {
        ensureLoaded()
        _data.value
    }

    override suspend fun refresh(): VehicleData = mutex.withLock {
        ensureLoaded()
        if (!scenario.configured) return@withLock _data.value
        val issue = scenario.readIssue
        if (issue != null) {
            // A failed read keeps the last-known values and their original read time.
            _data.value = _data.value.copy(readIssue = issue)
            return@withLock _data.value
        }
        val now = clock.instant()
        val (due, later) = pendingChanges.partition { !it.at.isAfter(now) }
        pendingChanges = later
        vehicle = due.sortedBy { it.at }.fold(vehicle) { current, timed -> current?.let(timed.change) }
        _data.value = VehicleData(
            setup = SetupState.CONFIGURED,
            snapshot = vehicle?.withAllowed(),
            lastReadAt = now,
            readIssue = null,
        )
        _data.value
    }

    override suspend fun send(action: VehicleAction): SendResult = mutex.withLock {
        ensureLoaded()
        _sent.value = _sent.value + action
        if (scenario.readIssue == ReadIssue.OFFLINE) return@withLock SendResult.Offline
        val current = vehicle ?: return@withLock SendResult.Rejected("No vehicle")
        // The pretend Home Assistant script rechecks state itself, exactly as the real one must.
        if (action !in DemoGuards.allowed(current, scenario.blockedActions)) {
            return@withLock SendResult.Rejected("Not available now")
        }
        if (scenario.commandsTakeEffect) schedule(action, clock.instant())
        SendResult.Accepted
    }

    private fun schedule(action: VehicleAction, now: Instant) {
        fun at(seconds: Long, change: (VehicleSnapshot) -> VehicleSnapshot) =
            TimedChange(now.plusSeconds(seconds), change)
        pendingChanges = pendingChanges + when (action) {
            VehicleAction.CLIMATE_START -> listOf(at(4) { it.copy(preconditioning = true) })
            VehicleAction.CLIMATE_STOP -> listOf(at(4) { it.copy(preconditioning = false) })
            VehicleAction.LOCK -> listOf(
                at(1) { it.copy(lockState = LockState.LOCKING) },
                at(3) { it.copy(lockState = LockState.LOCKED) },
            )
            VehicleAction.UNLOCK -> listOf(
                at(1) { it.copy(lockState = LockState.UNLOCKING) },
                at(3) { it.copy(lockState = LockState.UNLOCKED) },
            )
            VehicleAction.LIFTGATE_OPEN -> listOf(
                at(1) { it.copy(rearState = ClosureState.OPENING) },
                at(8) { it.copy(rearState = ClosureState.OPEN) },
            )
            VehicleAction.LIFTGATE_CLOSE -> listOf(
                at(1) { it.copy(rearState = ClosureState.CLOSING) },
                at(8) { it.copy(rearState = ClosureState.CLOSED) },
            )
            VehicleAction.TAILGATE_DROP -> listOf(
                at(1) { it.copy(rearState = ClosureState.OPENING) },
                at(4) { it.copy(rearState = ClosureState.OPEN) },
            )
            VehicleAction.FRUNK_OPEN -> listOf(
                at(1) { it.copy(frunkState = ClosureState.OPENING) },
                at(4) { it.copy(frunkState = ClosureState.OPEN) },
            )
            VehicleAction.STEERING_HEAT_ON -> listOf(at(3) { it.copy(steeringHeat = true) })
            VehicleAction.STEERING_HEAT_OFF -> listOf(at(3) { it.copy(steeringHeat = false) })
            VehicleAction.DRIVER_SEAT_HEAT_ON -> listOf(at(3) { it.copy(driverSeatHeat = HeatLevel.HIGH) })
            VehicleAction.DRIVER_SEAT_HEAT_OFF -> listOf(at(3) { it.copy(driverSeatHeat = HeatLevel.OFF) })
            VehicleAction.ALARM_ON -> listOf(at(2) { it.copy(alarmSounding = true) })
            VehicleAction.ALARM_OFF -> listOf(at(2) { it.copy(alarmSounding = false) })
        }
    }

    // ---- ServerSession ----

    override suspend fun server(): String? = mutex.withLock {
        ensureLoaded()
        settings.server
    }

    /** Simulated phone hand-off. No browser, intent or network request is involved. */
    override suspend fun signIn(origin: String): SignInResult {
        val outcome = mutex.withLock {
            ensureLoaded()
            settings.signIn
        }
        delay(signInDelay.toMillis())
        return when (outcome) {
            DemoSignIn.SUCCESS -> mutex.withLock {
                val next = if (scenario.configured) scenario.id else DemoScenarios.DEFAULT_ID
                updateSettings { it.copy(server = origin, scenarioId = next) }
                applyScenario(DemoScenarios.byId(next))
                SignInResult.Success
            }
            DemoSignIn.MISSING_PACKAGE -> mutex.withLock {
                updateSettings { it.copy(server = origin, scenarioId = "missing_package") }
                applyScenario(DemoScenarios.byId("missing_package"))
                SignInResult.SignedInMissingPackage
            }
            DemoSignIn.PHONE_UNAVAILABLE -> SignInResult.PhoneUnavailable
            DemoSignIn.CANCELLED -> SignInResult.Cancelled
            DemoSignIn.EXPIRED -> SignInResult.Expired
        }
    }

    override suspend fun disconnect(): DisconnectResult = mutex.withLock {
        ensureLoaded()
        updateSettings { it.copy(server = null, scenarioId = DemoScenarios.NOT_CONFIGURED_ID) }
        applyScenario(DemoScenarios.byId(DemoScenarios.NOT_CONFIGURED_ID))
        DisconnectResult.CLEAN
    }

    // ---- Demo-only controls, used by the selector screen and tests ----

    suspend fun selectScenario(id: String) = mutex.withLock {
        ensureLoaded()
        val next = DemoScenarios.byId(id)
        updateSettings { it.copy(scenarioId = next.id, server = if (next.configured) it.server ?: DEMO_SERVER else null) }
        applyScenario(next)
    }

    suspend fun setSignInOutcome(outcome: DemoSignIn) = mutex.withLock {
        ensureLoaded()
        updateSettings { it.copy(signIn = outcome) }
    }

    suspend fun setWatchSecure(secure: Boolean) = mutex.withLock {
        ensureLoaded()
        updateSettings { it.copy(watchSecure = secure) }
    }

    /** Someone walks up and shuts the frunk. The watch only finds out on its next read. */
    suspend fun closeFrunkByHand() = mutex.withLock {
        ensureLoaded()
        vehicle = vehicle?.copy(frunkState = ClosureState.CLOSED)
    }

    companion object {
        /** A reserved example name that can never resolve to a real server. */
        const val DEMO_SERVER = "https://ha.example.org"
    }
}
