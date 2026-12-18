package dev.zuba.rivian.data.ha

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.DisconnectResult
import dev.zuba.rivian.domain.ReadIssue
import dev.zuba.rivian.domain.SendResult
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.SignInResult
import dev.zuba.rivian.domain.StatusLine
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleHealth
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.testing.SchedulerClock
import dev.zuba.rivian.testing.UTC_FORMATTER
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The live backend against a fake Home Assistant over HTTPS, with time under test control.
 * These tests use the default build, which cannot send commands; CommandTest covers the rest.
 * Every test can inspect each request made.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveBackendTest {

    private val ha = FakeHa()
    private val vault = MemoryVault()
    private val store = InMemorySessionStore()
    private var serverChanges = 0
    private var syncChanges = 0

    /** Stands in for the phone's browser. By default the "user" signs in and approves. */
    private var phone: suspend (authorizeUrl: String, clientId: String, verifier: String) -> PhoneAuthResult = ::approve
    private val authorizeUrls = ArrayList<String>()

    @Before fun setUp() { ha.start() }

    @After fun tearDown() = ha.stop()

    private fun approveOn(server: FakeHa, authorizeUrl: String, clientId: String, verifier: String): PhoneAuthResult {
        val state = authorizeUrl.substringAfter("state=")
        val code = server.issueCode(clientId, verifier)
        // The form a watch really receives: forwarded by the phone's companion app.
        return PhoneAuthResult.Response("$COMPANION?code=$code&state=$state", REDIRECT)
    }

    @Suppress("RedundantSuspendModifier")
    private suspend fun approve(authorizeUrl: String, clientId: String, verifier: String): PhoneAuthResult =
        approveOn(ha, authorizeUrl, clientId, verifier)

    private fun TestScope.backend(clientId: String = CLIENT) = LiveBackend(
        api = HaApi(TestTls.client()),
        vault = vault,
        store = store,
        authorizer = { url, id, verifier ->
            authorizeUrls += url
            phone(url, id, verifier)
        },
        clientId = clientId,
        clock = SchedulerClock(testScheduler),
        scope = backgroundScope,
        io = StandardTestDispatcher(testScheduler),
        onServerChanged = { serverChanges++ },
        onSyncStateChanged = { syncChanges++ },
    )

    private fun apiCalls() = ha.paths().filter { it.contains("/api/") }

    // ---- Sign-in ----

    @Test fun `sign-in opens the confirmed server, exchanges the code on the watch, then reads`() = runTest {
        val backend = backend()
        assertThat(backend.cached().setup).isEqualTo(SetupState.NOT_CONFIGURED)

        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.Success)

        assertThat(authorizeUrls).hasSize(1)
        assertThat(authorizeUrls.single()).startsWith("${ha.origin}/auth/authorize?state=")
        assertThat(ha.paths()).containsExactly("POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}").inOrder()
        assertThat(backend.server()).isEqualTo(ha.origin)

        val data = backend.data.value
        assertThat(data.setup).isEqualTo(SetupState.CONFIGURED)
        assertThat(data.readIssue).isNull()
        assertThat(data.snapshot!!.batteryPct).isEqualTo(76)
        assertThat(data.lastReadAt).isEqualTo(SchedulerClock(testScheduler).instant())

        val stored = vault.load()!!
        assertThat(stored.origin).isEqualTo(ha.origin)
        assertThat(ha.refreshTokens).containsExactly(stored.refreshToken)
        assertThat(serverChanges).isEqualTo(1)
    }

    @Test fun `signed in but no package is its own result, and the sign-in is kept`() = runTest {
        ha.snapshot = json(404, Fixtures.ENTITY_NOT_FOUND)
        val backend = backend()

        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.SignedInMissingPackage)

        assertThat(backend.data.value.setup).isEqualTo(SetupState.CONFIGURED)
        assertThat(backend.data.value.readIssue).isEqualTo(ReadIssue.MISSING_PACKAGE)
        assertThat(backend.data.value.snapshot).isNull()
        assertThat(vault.load()).isNotNull()

        // Once the package exists, a plain refresh is enough: no second sign-in.
        ha.snapshot = json(200, Fixtures.R2_EXAMPLE)
        assertThat(backend.refresh().readIssue).isNull()
        assertThat(authorizeUrls).hasSize(1)
    }

    @Test fun `a build without a client identity cannot start sign-in`() = runTest {
        val result = backend(clientId = "  ").signIn(ha.origin)
        assertThat(result).isInstanceOf(SignInResult.Failed::class.java)
        assertThat(authorizeUrls).isEmpty()
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `an address that is not a clean https origin never reaches the phone`() = runTest {
        val backend = backend()
        val port = ha.server.port
        for (bad in listOf("http://localhost:$port", "https://user:pw@localhost:$port", "https://localhost:$port/api", "https://localhost:$port/?x=1", "")) {
            assertThat(backend.signIn(bad)).isInstanceOf(SignInResult.Failed::class.java)
        }
        assertThat(authorizeUrls).isEmpty()
        assertThat(ha.requests).isEmpty()
        assertThat(vault.load()).isNull()
    }

    @Test fun `a reply with the wrong state is rejected before any token request`() = runTest {
        phone = { _, clientId, verifier ->
            PhoneAuthResult.Response("$REDIRECT?code=${ha.issueCode(clientId, verifier)}&state=forged", REDIRECT)
        }
        val backend = backend()
        assertThat(backend.signIn(ha.origin)).isInstanceOf(SignInResult.Failed::class.java)
        assertThat(ha.requests).isEmpty()
        assertThat(vault.load()).isNull()
        assertThat(backend.server()).isNull()
    }

    @Test fun `a reply captured from one attempt cannot be replayed into the next`() = runTest {
        var first: PhoneAuthResult? = null
        phone = { url, clientId, verifier ->
            // The second attempt is answered with the first attempt's reply.
            first ?: approveOn(ha, url, clientId, verifier).also { first = it }
        }
        val backend = backend()
        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.Success)
        backend.disconnect()
        ha.requests.clear()

        assertThat(backend.signIn(ha.origin)).isInstanceOf(SignInResult.Failed::class.java)

        assertThat(ha.requests).isEmpty()
        assertThat(vault.load()).isNull()
        // Each attempt had its own state.
        assertThat(authorizeUrls.toSet()).hasSize(2)
    }

    @Test fun `a reply at the plain web redirect address is accepted too`() = runTest {
        phone = { url, clientId, verifier ->
            val state = url.substringAfter("state=")
            PhoneAuthResult.Response("$REDIRECT?code=${ha.issueCode(clientId, verifier)}&state=$state", REDIRECT)
        }
        assertThat(backend().signIn(ha.origin)).isEqualTo(SignInResult.Success)
    }

    @Test fun `a companion reply for another app or with the wrong state sends nothing`() = runTest {
        val replies = listOf<(String, String) -> String>(
            { code, state -> "com.google.android.wear:/3p_auth/other.app?code=$code&state=$state" },
            { code, _ -> "$COMPANION?code=$code&state=forged" },
            { code, _ -> "$COMPANION?code=$code" },
            { code, state -> "/3p_auth/dev.zuba.rivian?code=$code&state=$state" },
        )
        for (reply in replies) {
            phone = { url, clientId, verifier ->
                PhoneAuthResult.Response(reply(ha.issueCode(clientId, verifier), url.substringAfter("state=")), REDIRECT)
            }
            val backend = backend()
            val result = backend.signIn(ha.origin)
            assertThat(result).isInstanceOf(SignInResult.Failed::class.java)
            // The explanation never repeats the address it was given.
            assertThat((result as SignInResult.Failed).message).doesNotContain("other.app")
            assertThat(ha.requests).isEmpty()
            assertThat(vault.load()).isNull()
            assertThat(backend.server()).isNull()
        }
    }

    @Test fun `a reply delivered to a different address is rejected`() = runTest {
        phone = { url, clientId, verifier ->
            val state = url.substringAfter("state=")
            PhoneAuthResult.Response("https://wear.googleapis.com/3p_auth/other.app?code=${ha.issueCode(clientId, verifier)}&state=$state", REDIRECT)
        }
        assertThat(backend().signIn(ha.origin)).isInstanceOf(SignInResult.Failed::class.java)
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `declining on the phone is a cancellation and stores nothing`() = runTest {
        phone = { url, _, _ -> PhoneAuthResult.Response("$REDIRECT?error=access_denied&state=${url.substringAfter("state=")}", REDIRECT) }
        val backend = backend()
        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.Cancelled)
        assertThat(ha.requests).isEmpty()
        assertThat(vault.load()).isNull()
        assertThat(backend.cached().setup).isEqualTo(SetupState.NOT_CONFIGURED)
    }

    @Test fun `a disconnected phone is reported as such`() = runTest {
        phone = { _, _, _ -> PhoneAuthResult.PhoneUnavailable }
        assertThat(backend().signIn(ha.origin)).isEqualTo(SignInResult.PhoneUnavailable)
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `a request left unanswered for ten minutes expires and is discarded`() = runTest {
        phone = { url, clientId, verifier ->
            delay(Duration.ofMinutes(11).toMillis())
            approveOn(ha, url, clientId, verifier)
        }
        val backend = backend()
        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.Expired)
        assertThat(ha.requests).isEmpty()
        assertThat(vault.load()).isNull()
    }

    @Test fun `a failed code exchange is a failed sign-in, not a half-configured watch`() = runTest {
        // The phone step succeeds, but the code it returns is not one Home Assistant issued.
        phone = { url, _, _ -> PhoneAuthResult.Response("$REDIRECT?code=made-up&state=${url.substringAfter("state=")}", REDIRECT) }
        val backend = backend()
        assertThat(backend.signIn(ha.origin)).isInstanceOf(SignInResult.Failed::class.java)
        assertThat(ha.paths()).containsExactly("POST /auth/token")
        assertThat(vault.load()).isNull()
        assertThat(backend.server()).isNull()
    }

    @Test fun `a proxy that lets the phone in but blocks the watch is explained`() = runTest {
        phone = { url, clientId, verifier -> approveOn(ha, url, clientId, verifier).also { ha.intercept = html(200) } }
        val result = backend().signIn(ha.origin)
        assertThat(result).isInstanceOf(SignInResult.Failed::class.java)
        assertThat((result as SignInResult.Failed).message).contains("blocked the watch")
        assertThat(vault.load()).isNull()
    }

    // ---- Reads and tokens ----

    @Test fun `reads reuse the access token until it is close to expiry`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        ha.requests.clear()

        backend.refresh()
        advanceTimeBy(Duration.ofMinutes(20).toMillis())
        backend.refresh()
        assertThat(ha.paths()).containsExactly("GET ${HaApi.SNAPSHOT_PATH}", "GET ${HaApi.SNAPSHOT_PATH}")

        // 1800 s lifetime: past 29 minutes the token is refreshed first, without a phone.
        ha.requests.clear()
        advanceTimeBy(Duration.ofMinutes(9).toMillis() + 30_000)
        assertThat(backend.refresh().readIssue).isNull()
        assertThat(ha.paths()).containsExactly("POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}").inOrder()
        assertThat(authorizeUrls).hasSize(1)
    }

    @Test fun `a shorter lifetime from the server is honoured`() = runTest {
        ha.expiresIn = 120
        val backend = backend()
        backend.signIn(ha.origin)
        ha.requests.clear()

        advanceTimeBy(61_000)
        backend.refresh()
        assertThat(ha.paths()).containsExactly("POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}").inOrder()
    }

    @Test fun `a token refused early is refreshed once and the read repeated once`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        ha.requests.clear()
        ha.expireAccessTokens()

        assertThat(backend.refresh().readIssue).isNull()
        assertThat(ha.paths()).containsExactly(
            "GET ${HaApi.SNAPSHOT_PATH}", "POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}",
        ).inOrder()
    }

    @Test fun `if the fresh token is refused too, it stops and asks for sign-in`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        ha.requests.clear()
        // Refresh succeeds, but the API keeps refusing: never loop.
        ha.snapshot = json(401, """{"message":"Unauthorized"}""")

        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.AUTH_EXPIRED)
        assertThat(ha.paths()).containsExactly(
            "GET ${HaApi.SNAPSHOT_PATH}", "POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}",
        ).inOrder()
    }

    @Test fun `a revoked sign-in keeps the last values, asks to sign in again and stops asking the server`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        val readAt = backend.data.value.lastReadAt
        ha.revokeEverything()
        ha.requests.clear()
        syncChanges = 0

        val data = backend.refresh()
        assertThat(data.readIssue).isEqualTo(ReadIssue.AUTH_EXPIRED)
        assertThat(data.snapshot!!.batteryPct).isEqualTo(76)
        assertThat(data.lastReadAt).isEqualTo(readAt)
        assertThat(vault.load()).isNull()
        // The confirmed address stays, so Reconnect does not need it typed again.
        assertThat(backend.server()).isEqualTo(ha.origin)
        assertThat(syncChanges).isEqualTo(1)

        // With no sign-in left, later reads make no request at all.
        ha.requests.clear()
        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.AUTH_EXPIRED)
        assertThat(ha.requests).isEmpty()

        // Signing in again on the same server recovers, and replays nothing.
        assertThat(backend.signIn(ha.origin)).isEqualTo(SignInResult.Success)
        assertThat(ha.paths()).containsExactly("POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}").inOrder()
        assertThat(backend.data.value.readIssue).isNull()
    }

    @Test fun `overlapping refreshes share one read and one token refresh`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        advanceTimeBy(Duration.ofMinutes(40).toMillis())
        ha.requests.clear()

        val results = List(4) { async { backend.refresh() } }.awaitAll()

        assertThat(results.map { it.readIssue }.distinct()).containsExactly(null)
        assertThat(ha.paths()).containsExactly("POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}").inOrder()
    }

    @Test fun `an unreachable server keeps the last values with an offline warning`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        val before = backend.data.value
        ha.stop()

        val data = backend.refresh()
        assertThat(data.readIssue).isEqualTo(ReadIssue.OFFLINE)
        assertThat(data.snapshot).isEqualTo(before.snapshot)
        assertThat(data.lastReadAt).isEqualTo(before.lastReadAt)
        assertThat(vault.load()).isNotNull()
    }

    @Test fun `each read failure is recorded as its own warning and never ends the sign-in`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)

        ha.snapshot = json(404, Fixtures.ENTITY_NOT_FOUND)
        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.MISSING_PACKAGE)
        ha.snapshot = json(429, "")
        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.RATE_LIMITED)
        ha.snapshot = json(200, """{"nope":1}""")
        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.BAD_RESPONSE)
        ha.intercept = html(200)
        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.PROXY_AUTH)
        ha.intercept = html(302)
        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.PROXY_AUTH)

        assertThat(backend.data.value.snapshot!!.batteryPct).isEqualTo(76)
        assertThat(vault.load()).isNotNull()

        ha.intercept = null
        ha.snapshot = json(200, Fixtures.R2_EXAMPLE)
        assertThat(backend.refresh().readIssue).isNull()
    }

    @Test fun `a proxy blocking the token refresh is a proxy warning, and the sign-in survives it`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        advanceTimeBy(Duration.ofMinutes(40).toMillis())
        ha.intercept = html(200)

        assertThat(backend.refresh().readIssue).isEqualTo(ReadIssue.PROXY_AUTH)
        assertThat(vault.load()).isNotNull()

        ha.intercept = null
        assertThat(backend.refresh().readIssue).isNull()
    }

    @Test fun `a recent read of stale vehicle data still warns`() = runTest {
        ha.snapshot = json(200, Fixtures.R2_STALE)
        val backend = backend()
        backend.signIn(ha.origin)

        val data = backend.data.value
        val now = SchedulerClock(testScheduler).instant()
        assertThat(data.lastReadAt).isEqualTo(now)
        assertThat(data.snapshot!!.health).isEqualTo(VehicleHealth.STALE)
        val view = ViewStateReducer.reduce(data, CommandStatus.Idle, now, deviceSecure = true, timeFormatter = UTC_FORMATTER)
        assertThat(view.status).isEqualTo(StatusLine("Vehicle data stale", warning = true))
    }

    @Test fun `the cache is shown after a restart without touching the network`() = runTest {
        backend().signIn(ha.origin)
        ha.requests.clear()

        val restarted = backend()
        val data = restarted.cached()
        assertThat(data.setup).isEqualTo(SetupState.CONFIGURED)
        assertThat(data.snapshot!!.batteryPct).isEqualTo(76)
        assertThat(ha.requests).isEmpty()
        assertThat(authorizeUrls).hasSize(1)
    }

    // ---- This milestone is read-only ----

    @Test fun `nothing Home Assistant says can enable an action in a build without commands`() = runTest {
        // The example response allows climate_start.
        val backend = backend()
        backend.signIn(ha.origin)

        val snapshot = backend.data.value.snapshot!!
        assertThat(snapshot.supportedActions).isNotEmpty()
        assertThat(snapshot.allowedActions).isEmpty()
        assertThat(SnapshotParser.parse(store.read().snapshotJson!!)!!.allowedActions).isEmpty()

        val now = SchedulerClock(testScheduler).instant()
        val view = ViewStateReducer.reduce(backend.data.value, CommandStatus.Idle, now, deviceSecure = true, timeFormatter = UTC_FORMATTER)
        assertThat(view.controls.map { it.press }.distinct()).containsExactly(dev.zuba.rivian.domain.Press.None)
    }

    @Test fun `a build without commands makes no request for any action`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        ha.requests.clear()

        for (action in VehicleAction.entries) {
            assertThat(backend.send(action)).isInstanceOf(SendResult.Rejected::class.java)
        }
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `across sign-in, reads, failures and sign-out only three endpoints are ever called`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        backend.refresh()
        ha.expireAccessTokens()
        backend.refresh()
        VehicleAction.entries.forEach { backend.send(it) }
        backend.disconnect()

        assertThat(ha.paths().toSet()).containsExactly("POST /auth/token", "GET ${HaApi.SNAPSHOT_PATH}", "POST /auth/revoke")
        assertThat(apiCalls().filterNot { it.startsWith("GET ") }).isEmpty()
        assertThat(ha.requests.none { it.url.encodedPath.startsWith("/api/services") }).isTrue()
    }

    // ---- Disconnect and server change ----

    @Test fun `disconnect revokes on the server and clears everything on the watch`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        val refreshToken = vault.load()!!.refreshToken
        ha.requests.clear()
        serverChanges = 0

        assertThat(backend.disconnect()).isEqualTo(DisconnectResult.CLEAN)

        assertThat(ha.paths()).containsExactly("POST /auth/revoke")
        assertThat(ha.requests.single().body!!.utf8()).isEqualTo("token=$refreshToken")
        assertThat(ha.refreshTokens).isEmpty()
        assertThat(vault.load()).isNull()
        assertThat(backend.server()).isNull()
        assertThat(store.read().snapshotJson).isNull()
        assertThat(backend.data.value.setup).isEqualTo(SetupState.NOT_CONFIGURED)
        assertThat(backend.data.value.snapshot).isNull()
        assertThat(serverChanges).isEqualTo(1)

        ha.requests.clear()
        backend.refresh()
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `disconnect while offline still clears the watch and says revocation is unconfirmed`() = runTest {
        val backend = backend()
        backend.signIn(ha.origin)
        ha.stop()

        assertThat(backend.disconnect()).isEqualTo(DisconnectResult.REVOCATION_UNCONFIRMED)

        assertThat(vault.load()).isNull()
        assertThat(backend.server()).isNull()
        assertThat(store.read().snapshotJson).isNull()
        assertThat(backend.data.value.setup).isEqualTo(SetupState.NOT_CONFIGURED)
    }

    @Test fun `the background refresh choice survives a disconnect`() = runTest {
        store.update { it.copy(syncEnabled = false, tileInstalled = true) }
        val backend = backend()
        backend.signIn(ha.origin)
        backend.disconnect()
        assertThat(store.read().syncEnabled).isFalse()
        assertThat(store.read().tileInstalled).isTrue()
    }

    @Test fun `changing server revokes the old one and never shows its data under the new one`() = runTest {
        val other = FakeHa().start()
        try {
            val backend = backend()
            backend.signIn(ha.origin)
            val oldRefresh = vault.load()!!.refreshToken
            ha.requests.clear()
            serverChanges = 0

            // The second server has no package yet, so any data shown would have to be the first one's.
            other.snapshot = json(404, Fixtures.ENTITY_NOT_FOUND)
            phone = { url, clientId, verifier -> approveOn(other, url, clientId, verifier) }
            assertThat(backend.signIn(other.origin)).isEqualTo(SignInResult.SignedInMissingPackage)

            assertThat(authorizeUrls.last()).startsWith("${other.origin}/auth/authorize?state=")
            assertThat(backend.server()).isEqualTo(other.origin)
            assertThat(backend.data.value.snapshot).isNull()
            assertThat(backend.data.value.lastReadAt).isNull()
            assertThat(vault.load()!!.origin).isEqualTo(other.origin)
            assertThat(serverChanges).isEqualTo(1)

            // The old server only ever hears the revocation of its own token.
            assertThat(ha.paths()).containsExactly("POST /auth/revoke")
            assertThat(ha.requests.single().body!!.utf8()).isEqualTo("token=$oldRefresh")
            assertThat(ha.refreshTokens).isEmpty()
            // The new server never sees anything issued by the old one.
            val sent = other.requests.joinToString("\n") { "${it.headers["Authorization"]} ${it.body?.utf8()}" }
            assertThat(sent).doesNotContain(oldRefresh)
        } finally {
            other.stop()
        }
    }

    @Test fun `tokens issued by one server are never offered to another`() = runTest {
        val other = FakeHa().start()
        try {
            backend().signIn(ha.origin)
            // Simulate storage that somehow points at a different server than the tokens were issued by.
            store.update { it.copy(server = other.origin) }

            val data = backend().refresh()

            assertThat(data.readIssue).isEqualTo(ReadIssue.AUTH_EXPIRED)
            assertThat(other.requests).isEmpty()
        } finally {
            other.stop()
        }
    }


    private companion object {
        const val CLIENT = "https://client.example.org/rivian-watch"
        const val REDIRECT = "https://wear.googleapis.com/3p_auth/dev.zuba.rivian"
        const val COMPANION = "com.google.android.wear:/3p_auth/dev.zuba.rivian"
    }
}
