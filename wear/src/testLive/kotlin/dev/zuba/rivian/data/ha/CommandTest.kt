package dev.zuba.rivian.data.ha

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.domain.BlockReason
import dev.zuba.rivian.domain.CommandCoordinator
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.PendingObservation
import dev.zuba.rivian.domain.PressOutcome
import dev.zuba.rivian.domain.SendResult
import dev.zuba.rivian.domain.SignInResult
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.testing.SchedulerClock
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The command path against a fake Home Assistant over HTTPS: the one request itself, the
 * three switches that must all be on before it is made, and what the watch shows afterwards.
 * Every test counts the requests that reached the script endpoint.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommandTest {

    private val ha = FakeHa()
    private val vault = MemoryVault()
    private val store = InMemorySessionStore()
    private var kept = 0
    private var process: Job? = null

    @Before fun setUp() { ha.start() }

    @After fun tearDown() = ha.stop()

    private fun TestScope.backend(commandsAvailable: Boolean = true) = LiveBackend(
        api = HaApi(TestTls.client()),
        vault = vault,
        store = store,
        authorizer = { url, clientId, verifier ->
            val code = ha.issueCode(clientId, verifier)
            PhoneAuthResult.Response("$COMPANION?code=$code&state=${url.substringAfter("state=")}", REDIRECT)
        },
        clientId = CLIENT,
        clock = SchedulerClock(testScheduler),
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        commandsAvailable = commandsAvailable,
    )

    /** Signed in, with the watch's own switch turned on. Home Assistant allows climate_start. */
    private suspend fun TestScope.readyBackend(): LiveBackend {
        val backend = backend()
        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.Success)
        backend.setEnabled(true)
        return backend
    }

    /** A coordinator as one app process would build it. */
    private fun TestScope.coordinator(backend: LiveBackend): CommandCoordinator {
        val job = Job(backgroundScope.coroutineContext[Job]).also { process = it }
        return CommandCoordinator(
            backend, { true }, SchedulerClock(testScheduler), CoroutineScope(backgroundScope.coroutineContext + job),
            observations = SessionObservationStore(store), keeper = { kept++ },
        )
    }

    /** Moves the test clock forward in steps, letting real network replies arrive in between. */
    private suspend fun TestScope.runUntil(seconds: Int = 30, done: () -> Boolean) {
        repeat(seconds * 4) {
            if (done()) return
            advanceTimeBy(250)
            withContext(Dispatchers.Default) { delay(20) }
            runCurrent()
        }
        withContext(Dispatchers.Default) { delay(50) }
        runCurrent()
    }

    private fun preconditioningOn() = json(200, Fixtures.R2_EXAMPLE.replace("\"preconditioning\": false", "\"preconditioning\": true"))

    private fun allowing(vararg actions: String) = json(
        200,
        Fixtures.R2_EXAMPLE.replace("\"allowed_actions\": [\"climate_start\"]", "\"allowed_actions\": [${actions.joinToString { "\"$it\"" }}]"),
    )

    private fun snapshotReads() = ha.count(HaApi.SNAPSHOT_PATH)

    // ---- The request itself ----

    @Test fun `each action is one POST to the fixed script carrying only its name`() = runTest {
        val backend = readyBackend()
        val token = vault.load()!!.accessToken!!
        ha.command = { FakeHa.verdict("sent") }
        val api = HaApi(TestTls.client())

        for (action in VehicleAction.entries) {
            ha.requests.clear()
            assertThat(api.sendCommand(ha.origin, token, action)).isEqualTo(CommandOutcome.Sent)

            val request = ha.requests.single()
            assertThat(request.method).isEqualTo("POST")
            assertThat(request.url.encodedPath).isEqualTo("/api/services/script/rivian_watch_command")
            assertThat(request.url.query).isEqualTo("return_response")
            assertThat(request.headers["Authorization"]).isEqualTo("Bearer $token")
            assertThat(request.headers["Content-Type"]).startsWith("application/json")
            val body = JSONObject(request.body!!.utf8())
            // Nothing but the fixed name: no entity, service, target, template or value.
            assertThat(body.keys().asSequence().toList()).containsExactly("command")
            assertThat(body.getString("command")).isEqualTo(action.wire)
        }
        assertThat(ha.commands).containsExactlyElementsIn(VehicleAction.entries.map { it.wire }).inOrder()
        assertThat(backend.isEnabled()).isTrue()
    }

    @Test fun `every reply is classified as it is and none is ever retried`() = runTest {
        readyBackend()
        val token = vault.load()!!.accessToken!!
        val api = HaApi(TestTls.client())
        val cases: List<Pair<MockResponse, CommandOutcome>> = listOf(
            FakeHa.verdict("sent") to CommandOutcome.Sent,
            FakeHa.verdict("no_change") to CommandOutcome.NoChange,
            FakeHa.verdict("rejected", "not_enabled") to CommandOutcome.Refused(Refusal.NOT_ENABLED),
            FakeHa.verdict("rejected", "unknown_command") to CommandOutcome.Refused(Refusal.UNKNOWN_COMMAND),
            FakeHa.verdict("rejected", "not_supported") to CommandOutcome.Refused(Refusal.NOT_SUPPORTED),
            FakeHa.verdict("rejected", "vehicle_stale") to CommandOutcome.Refused(Refusal.VEHICLE_STALE),
            FakeHa.verdict("rejected", "not_parked") to CommandOutcome.Refused(Refusal.NOT_PARKED),
            FakeHa.verdict("rejected", "unavailable") to CommandOutcome.Refused(Refusal.UNAVAILABLE),
            FakeHa.verdict("rejected", "protected_mode") to CommandOutcome.Refused(Refusal.PROTECTED_MODE),
            FakeHa.verdict("rejected", "wrong_state") to CommandOutcome.Refused(Refusal.WRONG_STATE),
            FakeHa.verdict("rejected", "not_ready") to CommandOutcome.Refused(Refusal.NOT_READY),
            FakeHa.verdict("rejected", "something_new") to CommandOutcome.Refused(Refusal.DECLINED),
            FakeHa.verdict("rejected") to CommandOutcome.Refused(Refusal.DECLINED),
            // An unknown result is not taken as success or as refusal.
            FakeHa.verdict("maybe") to CommandOutcome.Unknown,
            json(200, """{"changed_states":[],"service_response":null}""") to CommandOutcome.Unknown,
            json(200, "[]") to CommandOutcome.Unknown,
            json(200, "not json") to CommandOutcome.Unknown,
            json(400, """{"message":"Service not found."}""") to CommandOutcome.Refused(Refusal.DECLINED),
            json(401, """{"message":"Unauthorized"}""") to CommandOutcome.Unauthorized,
            html(401) to CommandOutcome.ProxyAuth,
            html(403) to CommandOutcome.ProxyAuth,
            html(200) to CommandOutcome.ProxyAuth,
            MockResponse.Builder().code(302).addHeader("Location", "${ha.origin}/login").build() to CommandOutcome.ProxyAuth,
            MockResponse.Builder().code(307).addHeader("Location", "${ha.origin}${FakeHa.COMMAND_PATH}").build() to CommandOutcome.ProxyAuth,
            json(429, """{"message":"Too many requests"}""") to CommandOutcome.RateLimited,
            // The script may have started before the error.
            json(500, """{"message":"Internal error"}""") to CommandOutcome.Unknown,
            MockResponse(502) to CommandOutcome.Unknown,
            MockResponse(504) to CommandOutcome.Unknown,
        )
        for ((reply, expected) in cases) {
            ha.requests.clear()
            ha.intercept = reply
            assertThat(api.sendCommand(ha.origin, token, VehicleAction.CLIMATE_START)).isEqualTo(expected)
            // One request whatever came back: no retry, no followed redirect.
            assertThat(ha.requests).hasSize(1)
        }
    }

    @Test fun `only a request that never left the watch counts as not sent`() = runTest {
        readyBackend()
        val token = vault.load()!!.accessToken!!
        val api = HaApi(TestTls.client())

        // The connection drops after the request has gone out: the outcome is unknown.
        ha.intercept = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        ha.requests.clear()
        assertThat(api.sendCommand(ha.origin, token, VehicleAction.LOCK)).isEqualTo(CommandOutcome.Unknown)
        assertThat(ha.requests).hasSize(1)

        // A reply that never arrives is cut off by the client, and is unknown too.
        val impatient = HaApi(TestTls.client(), commandTimeout = Duration.ofMillis(400))
        ha.intercept = MockResponse.Builder().code(200).headersDelay(5, TimeUnit.SECONDS).build()
        ha.requests.clear()
        assertThat(impatient.sendCommand(ha.origin, token, VehicleAction.LOCK)).isEqualTo(CommandOutcome.Unknown)
        assertThat(ha.requests).hasSize(1)

        // Cleartext is refused before any connection is made.
        ha.requests.clear()
        assertThat(api.sendCommand(ha.origin.replace("https://", "http://"), token, VehicleAction.LOCK)).isEqualTo(CommandOutcome.NotSent)
        assertThat(ha.requests).isEmpty()

        // Nothing is listening: the request cannot have arrived.
        ha.stop()
        assertThat(HaApi(TestTls.client()).sendCommand(ha.origin, token, VehicleAction.LOCK)).isEqualTo(CommandOutcome.NotSent)
    }

    @Test fun `a command waits longer for its answer than a read does, and is still one request`() = runTest {
        readyBackend()
        val token = vault.load()!!.accessToken!!
        // Home Assistant answers a command only after the integration has woken the car.
        val api = HaApi(TestTls.client(), callTimeout = Duration.ofMillis(300), commandTimeout = Duration.ofSeconds(10))
        val late = FakeHa.verdict("sent").newBuilder().headersDelay(1200, TimeUnit.MILLISECONDS).build()

        ha.intercept = late
        ha.requests.clear()
        assertThat(api.sendCommand(ha.origin, token, VehicleAction.CLIMATE_START)).isEqualTo(CommandOutcome.Sent)
        assertThat(ha.requests).hasSize(1)

        // The same delay on a read is cut off as before.
        ha.intercept = late
        assertThat(api.readSnapshot(ha.origin, token)).isEqualTo(ReadOutcome.Offline)
    }

    // ---- The switches ----

    @Test fun `a build without commands cannot be switched on from the watch`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = backend(commandsAvailable = false)
        backend.signIn(ha.origin)

        assertThat(backend.available).isFalse()
        backend.setEnabled(true)
        backend.refresh()

        assertThat(backend.isEnabled()).isFalse()
        assertThat(store.read().commandsEnabled).isFalse()
        assertThat(backend.data.value.snapshot!!.allowedActions).isEmpty()
        VehicleAction.entries.forEach { assertThat(backend.send(it)).isInstanceOf(SendResult.Rejected::class.java) }
        assertThat(ha.commandPosts).isEqualTo(0)
    }

    @Test fun `the watch's own switch starts off, and off means read-only`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = backend()
        backend.signIn(ha.origin)
        backend.refresh()

        assertThat(backend.available).isTrue()
        assertThat(backend.isEnabled()).isFalse()
        // Home Assistant allows climate_start, but nothing past the backend ever sees that.
        assertThat(backend.data.value.snapshot!!.allowedActions).isEmpty()
        assertThat(SnapshotParser.parse(store.read().snapshotJson!!)!!.allowedActions).isEmpty()
        VehicleAction.entries.forEach { assertThat(backend.send(it)).isEqualTo(SendResult.Rejected("Not enabled")) }
        assertThat(ha.commandPosts).isEqualTo(0)
    }

    @Test fun `with both switches on only what Home Assistant allows can be sent`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = readyBackend()

        assertThat(backend.data.value.snapshot!!.allowedActions).containsExactly(VehicleAction.CLIMATE_START)
        for (action in VehicleAction.entries - VehicleAction.CLIMATE_START) {
            assertThat(backend.send(action)).isEqualTo(SendResult.Rejected("Not enabled"))
        }
        assertThat(ha.commandPosts).isEqualTo(0)

        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Accepted)
        assertThat(ha.commands).containsExactly("climate_start")
    }

    @Test fun `switching controls off takes effect at once, before any new read`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = readyBackend()
        val readsBefore = snapshotReads()

        backend.setEnabled(false)

        assertThat(snapshotReads()).isEqualTo(readsBefore)
        assertThat(backend.data.value.snapshot!!.allowedActions).isEmpty()
        assertThat(SnapshotParser.parse(store.read().snapshotJson!!)!!.allowedActions).isEmpty()
        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Rejected("Not enabled"))
        assertThat(ha.commandPosts).isEqualTo(0)
    }

    @Test fun `signing out or changing server switches controls off again`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = readyBackend()
        assertThat(store.read().commandsEnabled).isTrue()

        backend.disconnect()
        assertThat(store.read().commandsEnabled).isFalse()

        backend.signIn(ha.origin)
        assertThat(backend.isEnabled()).isFalse()
        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Rejected("Not enabled"))
        assertThat(ha.commandPosts).isEqualTo(0)
    }

    @Test fun `the script's own refusals reach the watch as short reasons`() = runTest {
        val backend = readyBackend()
        val reasons = mapOf(
            "not_enabled" to "Not enabled", "not_parked" to "Not parked", "vehicle_stale" to "Vehicle stale",
            "unavailable" to "Unavailable", "protected_mode" to "Protected mode", "wrong_state" to "State changed",
            "not_supported" to "Not supported", "unknown_command" to "Unknown command", "anything_else" to "HA declined",
            "not_ready" to "Car not ready",
        )
        for ((code, text) in reasons) {
            ha.command = { FakeHa.verdict("rejected", code) }
            assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Rejected(text))
            // Short enough for the tile's status line.
            assertThat(text.length).isAtMost(15)
        }
        ha.command = { FakeHa.verdict("no_change") }
        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Accepted)
        ha.command = { json(500, "{}") }
        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Ambiguous)
        ha.command = null // the script is not installed
        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Rejected("HA declined"))
    }

    @Test fun `an expiring token is renewed before the request, and the request is still sent once`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = readyBackend()
        ha.requests.clear()
        advanceTimeBy(31 * 60_000L) // past the access token's stated half hour

        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Accepted)

        assertThat(ha.paths()).containsExactly("POST /auth/token", "POST ${FakeHa.COMMAND_PATH}").inOrder()
    }

    @Test fun `a token refused at the script is not renewed and replayed`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = readyBackend()
        ha.expireAccessTokens() // Home Assistant no longer knows the token; the watch thinks it is fine
        ha.requests.clear()

        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Rejected("Sign in again"))

        assertThat(ha.paths()).containsExactly("POST ${FakeHa.COMMAND_PATH}")
        assertThat(ha.commands).isEmpty()
    }

    @Test fun `with Home Assistant unreachable nothing is sent and it says offline`() = runTest {
        ha.command = { FakeHa.verdict("sent") }
        val backend = readyBackend()
        ha.stop()

        assertThat(backend.send(VehicleAction.CLIMATE_START)).isEqualTo(SendResult.Offline)
        assertThat(ha.commands).isEmpty()
    }

    // ---- A press, end to end ----

    @Test fun `observed - one request, then the result is read back`() = runTest {
        val backend = readyBackend()
        ha.command = { ha.snapshot = preconditioningOn(); FakeHa.verdict("sent") }
        val coordinator = coordinator(backend)

        val outcome = coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)

        assertThat(outcome).isEqualTo(PressOutcome.Dispatched(VehicleAction.CLIMATE_START))
        // Accepted by Home Assistant is a request, not proof.
        assertThat(coordinator.status.value).isInstanceOf(CommandStatus.Pending::class.java)
        assertThat(kept).isEqualTo(1)

        runUntil { coordinator.status.value !is CommandStatus.Pending }
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.CLIMATE_START))
        assertThat(backend.data.value.snapshot!!.preconditioning).isTrue()
        runUntil(seconds = 60) { false }
        assertThat(ha.commands).containsExactly("climate_start")
        assertThat(store.read().pendingObservation).isNull()
    }

    @Test fun `rejected - the script's reason is shown and nothing is watched for`() = runTest {
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("rejected", "not_parked") }
        val coordinator = coordinator(backend)

        val outcome = coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)

        assertThat(outcome).isEqualTo(PressOutcome.NotSent(SendResult.Rejected("Not parked")))
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Rejected(VehicleAction.CLIMATE_START, "Not parked"))
        val reads = snapshotReads()
        // The keep-alive was asked for before the answer was known, and finds nothing to wait for.
        coordinator.awaitObservation()
        runUntil(seconds = 40) { false }
        assertThat(snapshotReads()).isEqualTo(reads)
        assertThat(ha.commandPosts).isEqualTo(1)
        assertThat(kept).isEqualTo(1)
        assertThat(store.read().pendingObservation).isNull()
    }

    @Test fun `unconfirmed - accepted but never seen, so it asks for a check and blocks another try`() = runTest {
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("sent") } // the car never changes
        val coordinator = coordinator(backend)
        coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)
        val readsAtDispatch = snapshotReads()

        runUntil { coordinator.status.value !is CommandStatus.Pending }

        assertThat(coordinator.status.value).isEqualTo(CommandStatus.NotConfirmed(VehicleAction.CLIMATE_START))
        assertThat(snapshotReads() - readsAtDispatch).isIn(1..5)
        // Another press is refused until the user has checked.
        assertThat(coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.BUSY))
        assertThat(ha.commandPosts).isEqualTo(1)

        coordinator.freshCheck()
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Idle)
        assertThat(ha.commandPosts).isEqualTo(1)
    }

    @Test fun `unclear reply - settled by reading, never by asking again`() = runTest {
        val backend = readyBackend()
        // Home Assistant errors, but the car acted anyway.
        ha.command = { ha.snapshot = preconditioningOn(); json(500, """{"message":"Internal error"}""") }
        val coordinator = coordinator(backend)

        val outcome = coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)
        assertThat(outcome).isEqualTo(PressOutcome.Dispatched(VehicleAction.CLIMATE_START))

        runUntil { coordinator.status.value !is CommandStatus.Pending }
        assertThat(coordinator.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.CLIMATE_START))
        assertThat(ha.commandPosts).isEqualTo(1)
    }

    @Test fun `a double tap is one request`() = runTest {
        val backend = readyBackend()
        ha.command = { ha.snapshot = preconditioningOn(); FakeHa.verdict("sent") }
        val coordinator = coordinator(backend)

        val outcomes = (1..4).map { async { coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false) } }.awaitAll()

        assertThat(outcomes.count { it is PressOutcome.Dispatched }).isEqualTo(1)
        assertThat(outcomes.count { it == PressOutcome.Blocked(BlockReason.BUSY) }).isEqualTo(3)
        runUntil { coordinator.status.value !is CommandStatus.Pending }
        assertThat(ha.commandPosts).isEqualTo(1)
    }

    @Test fun `a control that changed elsewhere is not sent, in either direction`() = runTest {
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("sent") }
        // The tile was drawn offering Start; meanwhile climate was started some other way.
        ha.snapshot = preconditioningOn()
        val coordinator = coordinator(backend)

        val outcome = coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)

        assertThat(outcome).isEqualTo(PressOutcome.StateChanged)
        assertThat(ha.commandPosts).isEqualTo(0)
    }

    @Test fun `an action needing confirmation is not sent from a single tap`() = runTest {
        ha.snapshot = allowing("unlock", "frunk_open", "liftgate_open")
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("sent") }
        val coordinator = coordinator(backend)

        assertThat(coordinator.press(ControlId.LOCK, VehicleAction.UNLOCK, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.NEEDS_CONFIRMATION))
        assertThat(coordinator.press(ControlId.REAR, VehicleAction.LIFTGATE_OPEN, confirmed = false))
            .isEqualTo(PressOutcome.Blocked(BlockReason.NEEDS_CONFIRMATION))
        assertThat(ha.commandPosts).isEqualTo(0)

        assertThat(coordinator.press(ControlId.LOCK, VehicleAction.UNLOCK, confirmed = true))
            .isEqualTo(PressOutcome.Dispatched(VehicleAction.UNLOCK))
        assertThat(ha.commands).containsExactly("unlock")
    }

    @Test fun `stale vehicle data or a failed read sends nothing`() = runTest {
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("sent") }
        val coordinator = coordinator(backend)

        ha.snapshot = json(200, Fixtures.R2_STALE)
        assertThat(coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)).isEqualTo(PressOutcome.StateChanged)

        ha.snapshot = json(500, "{}")
        assertThat(coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)).isEqualTo(PressOutcome.StateChanged)

        ha.snapshot = html(200)
        assertThat(coordinator.press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)).isEqualTo(PressOutcome.StateChanged)

        assertThat(ha.commandPosts).isEqualTo(0)
    }

    @Test fun `after the process is killed, the new one reads and sends nothing`() = runTest {
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("sent") }
        coordinator(backend).press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)
        assertThat(store.read().pendingObservation?.action).isEqualTo(VehicleAction.CLIMATE_START)
        process!!.cancel()
        ha.requests.clear()
        ha.snapshot = preconditioningOn()

        // A new process over the same storage.
        val restarted = coordinator(backend())
        restarted.resumeObservation()
        assertThat(restarted.status.value).isInstanceOf(CommandStatus.Pending::class.java)
        runUntil { restarted.status.value !is CommandStatus.Pending }

        assertThat(restarted.status.value).isEqualTo(CommandStatus.Observed(VehicleAction.CLIMATE_START))
        assertThat(ha.paths().toSet()).containsExactly("GET ${HaApi.SNAPSHOT_PATH}")
        assertThat(store.read().pendingObservation).isNull()
    }

    @Test fun `what is stored for a restart names an action and a time and nothing else`() = runTest {
        val backend = readyBackend()
        ha.command = { FakeHa.verdict("sent") }
        coordinator(backend).press(ControlId.CLIMATE, VehicleAction.CLIMATE_START, confirmed = false)

        val marker: PendingObservation = store.read().pendingObservation!!
        assertThat(marker.action).isEqualTo(VehicleAction.CLIMATE_START)
        // The store offers load, save and clear. There is no call on it, or on the coordinator's
        // resume path, that takes an action to send.
        assertThat(SessionObservationStore::class.java.declaredMethods.map { it.name }.filterNot { it.contains('$') }.toSet())
            .containsExactly("load", "save", "clear")
    }

    private companion object {
        const val CLIENT = "https://client.example.org/rivian-watch"
        const val REDIRECT = "https://wear.googleapis.com/3p_auth/dev.zuba.rivian"
        const val COMPANION = "com.google.android.wear:/3p_auth/dev.zuba.rivian"
    }
}
