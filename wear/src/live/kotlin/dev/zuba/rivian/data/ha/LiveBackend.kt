package dev.zuba.rivian.data.ha

import dev.zuba.rivian.domain.CommandSwitch
import dev.zuba.rivian.domain.DisconnectResult
import dev.zuba.rivian.domain.ReadIssue
import dev.zuba.rivian.domain.SendResult
import dev.zuba.rivian.domain.ServerSession
import dev.zuba.rivian.domain.ServerUrl
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.SignInResult
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.VehicleRepository
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The real backend: the user's own Home Assistant.
 *
 * It is read-only unless two switches are both on: [commandsAvailable], fixed when the app is
 * built, and the user's own setting on this watch. With either off, [send] makes no request
 * and every snapshot has its `allowed_actions` emptied before anything else sees it, so no
 * screen can offer an action. Home Assistant's `allowed_actions` is a third, separate gate.
 */
class LiveBackend(
    private val api: HaApi,
    private val vault: TokenVault,
    private val store: SessionStore,
    private val authorizer: PhoneAuthorizer,
    /** Public app metadata: the URL of the publisher's client identification page. */
    private val clientId: String,
    private val clock: Clock,
    private val scope: CoroutineScope,
    /** Keystore and file work stays off the main thread. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The server or its sign-in was replaced or removed: anything pending for the old one must go. */
    private val onServerChanged: suspend () -> Unit = {},
    /** Something changed that decides whether background reads should run. */
    private val onSyncStateChanged: suspend () -> Unit = {},
    /** Whether this build may send commands at all. Decided at build time; off by default. */
    private val commandsAvailable: Boolean = false,
) : VehicleRepository, ServerSession, CommandSwitch {

    private val _data = MutableStateFlow(VehicleData())
    override val data: StateFlow<VehicleData> = _data.asStateFlow()

    private val loadMutex = Mutex()
    private var loaded = false
    private val tokenMutex = Mutex()
    private val refreshLock = Any()
    private var refreshInFlight: Deferred<VehicleData>? = null

    // ---- Reads ----

    override suspend fun cached(): VehicleData {
        loadMutex.withLock {
            if (!loaded) {
                _data.value = store.read().toVehicleData()
                loaded = true
            }
        }
        return _data.value
    }

    /** One read. Callers that arrive while a read is under way share its result instead of adding another. */
    override suspend fun refresh(): VehicleData {
        val read = synchronized(refreshLock) {
            refreshInFlight?.takeIf { it.isActive } ?: scope.async { readOnce() }.also { refreshInFlight = it }
        }
        return read.await()
    }

    private suspend fun readOnce(): VehicleData {
        cached()
        val server = store.read().server ?: return publish(Session())

        var token = when (val result = accessToken(server, force = false)) {
            is AccessToken.Ok -> result.value
            is AccessToken.Unavailable -> return recordFailure(result.issue)
        }
        var outcome = api.readSnapshot(server, token)
        if (outcome == ReadOutcome.Unauthorized) {
            // The access token was refused before its stated expiry. Get a new one and read once more.
            token = when (val result = accessToken(server, force = true)) {
                is AccessToken.Ok -> result.value
                is AccessToken.Unavailable -> return recordFailure(result.issue)
            }
            outcome = api.readSnapshot(server, token)
        }
        return when (outcome) {
            is ReadOutcome.Ok -> {
                val now = clock.instant()
                publish(
                    store.update {
                        // With controls off, nothing downstream ever learns what Home Assistant would allow.
                        val visible = if (commandsOn(it)) outcome.snapshot else outcome.snapshot.copy(allowedActions = emptySet())
                        it.copy(snapshotJson = SnapshotParser.encode(visible), lastReadAt = now, readIssue = null)
                    }
                )
            }
            ReadOutcome.Unauthorized -> recordFailure(ReadIssue.AUTH_EXPIRED)
            ReadOutcome.ProxyAuth -> recordFailure(ReadIssue.PROXY_AUTH)
            ReadOutcome.MissingPackage -> recordFailure(ReadIssue.MISSING_PACKAGE)
            ReadOutcome.RateLimited -> recordFailure(ReadIssue.RATE_LIMITED)
            ReadOutcome.Offline -> recordFailure(ReadIssue.OFFLINE)
            ReadOutcome.BadResponse -> recordFailure(ReadIssue.BAD_RESPONSE)
        }
    }

    /** A failed read keeps the last good values and only records why this one failed. */
    private suspend fun recordFailure(issue: ReadIssue): VehicleData {
        val result = publish(store.update { it.copy(readIssue = issue) })
        // Background reads stop on a dead sign-in until setup is fixed.
        if (issue == ReadIssue.AUTH_EXPIRED) onSyncStateChanged()
        return result
    }

    private fun publish(session: Session): VehicleData = session.toVehicleData().also { _data.value = it }

    private fun Session.toVehicleData(): VehicleData =
        if (server == null) VehicleData()
        else VehicleData(
            setup = SetupState.CONFIGURED,
            snapshot = snapshotJson?.let(SnapshotParser::parse),
            lastReadAt = lastReadAt,
            readIssue = readIssue,
        )

    // ---- Tokens ----

    private sealed interface AccessToken {
        data class Ok(val value: String) : AccessToken
        data class Unavailable(val issue: ReadIssue) : AccessToken
    }

    /** Returns a usable access token for [server], refreshing it if needed. Refreshes never overlap. */
    private suspend fun accessToken(server: String, force: Boolean): AccessToken = tokenMutex.withLock {
        val stored = loadTokens()
        // Tokens are bound to the server they were issued by and are never offered to another.
        if (stored == null || stored.origin != server) return AccessToken.Unavailable(ReadIssue.AUTH_EXPIRED)

        val now = clock.instant()
        val current = stored.accessToken
        val expiresAt = stored.accessExpiresAt
        if (!force && current != null && expiresAt != null && now.isBefore(expiresAt.minus(EXPIRY_MARGIN))) {
            return AccessToken.Ok(current)
        }
        when (val result = api.refresh(server, clientId, stored.refreshToken)) {
            is TokenOutcome.Ok -> {
                saveTokens(
                    stored.copy(
                        accessToken = result.accessToken,
                        accessExpiresAt = now.plus(result.expiresIn),
                        refreshToken = result.refreshToken ?: stored.refreshToken,
                    )
                )
                AccessToken.Ok(result.accessToken)
            }
            // Revoked or expired on the server. The dead tokens are removed; the server address stays for Reconnect.
            TokenOutcome.Rejected -> {
                clearTokens()
                AccessToken.Unavailable(ReadIssue.AUTH_EXPIRED)
            }
            TokenOutcome.ProxyAuth -> AccessToken.Unavailable(ReadIssue.PROXY_AUTH)
            TokenOutcome.Offline -> AccessToken.Unavailable(ReadIssue.OFFLINE)
        }
    }

    private suspend fun loadTokens(): StoredTokens? = withContext(io) { vault.load() }

    private suspend fun saveTokens(tokens: StoredTokens) = withContext(io) { vault.save(tokens) }

    private suspend fun clearTokens() = withContext(io) { vault.clear() }

    /** Whether a sign-in is stored at all. Says nothing about whether the server still accepts it. */
    suspend fun hasSignIn(): Boolean = loadTokens() != null

    // ---- Commands ----

    private fun commandsOn(session: Session): Boolean = commandsAvailable && session.commandsEnabled

    override val available: Boolean get() = commandsAvailable

    override suspend fun isEnabled(): Boolean = commandsOn(store.read())

    override suspend fun setEnabled(enabled: Boolean) {
        cached()
        val session = store.update { current ->
            val on = commandsAvailable && enabled
            // Turning controls off takes effect at once: the cached snapshot stops offering anything.
            val snapshot = if (on) current.snapshotJson else current.snapshotJson?.let(SnapshotParser::parse)
                ?.copy(allowedActions = emptySet())?.let(SnapshotParser::encode)
            current.copy(commandsEnabled = on, snapshotJson = snapshot)
        }
        publish(session)
        // Turning them on shows nothing new until Home Assistant has been read again.
        if (commandsOn(session)) refresh()
    }

    /**
     * Exactly one request, or none. Never repeated here or by anything that calls this: not
     * after a token refresh, a timeout, an error or a restart.
     */
    override suspend fun send(action: VehicleAction): SendResult {
        cached()
        val session = store.read()
        if (!commandsOn(session)) return SendResult.Rejected("Not enabled")
        val server = session.server ?: return SendResult.Rejected("Not set up")
        // The caller has just read fresh state. This is the same rule, checked again where it is used.
        if (_data.value.snapshot?.allowedActions?.contains(action) != true) return SendResult.Rejected("Not enabled")

        // The token is renewed first if it is about to run out, so the request itself is sent once.
        val token = when (val result = accessToken(server, force = false)) {
            is AccessToken.Ok -> result.value
            is AccessToken.Unavailable -> return when (result.issue) {
                ReadIssue.OFFLINE -> SendResult.Offline
                ReadIssue.PROXY_AUTH -> SendResult.Rejected("Proxy blocked")
                else -> SendResult.Rejected("Sign in again")
            }
        }
        return when (val outcome = api.sendCommand(server, token, action)) {
            CommandOutcome.Sent, CommandOutcome.NoChange -> SendResult.Accepted
            is CommandOutcome.Refused -> SendResult.Rejected(outcome.reason.text())
            // Refused before anything ran. The next read renews the sign-in; this press is over.
            CommandOutcome.Unauthorized -> SendResult.Rejected("Sign in again")
            CommandOutcome.ProxyAuth -> SendResult.Rejected("Proxy blocked")
            CommandOutcome.RateLimited -> SendResult.Rejected("HA busy")
            CommandOutcome.NotSent -> SendResult.Offline
            CommandOutcome.Unknown -> SendResult.Ambiguous
        }
    }

    /** Short enough for the tile's status line, after "Not sent • ". */
    private fun Refusal.text(): String = when (this) {
        Refusal.NOT_ENABLED -> "Not enabled"
        Refusal.UNKNOWN_COMMAND -> "Unknown command"
        Refusal.NOT_SUPPORTED -> "Not supported"
        Refusal.VEHICLE_STALE -> "Vehicle stale"
        Refusal.NOT_PARKED -> "Not parked"
        Refusal.UNAVAILABLE -> "Unavailable"
        Refusal.PROTECTED_MODE -> "Protected mode"
        Refusal.NOT_READY -> "Car not ready"
        Refusal.WRONG_STATE -> "State changed"
        Refusal.DECLINED -> "HA declined"
    }

    // ---- Server and sign-in ----

    override suspend fun server(): String? = store.read().server

    override suspend fun signIn(origin: String): SignInResult {
        if (clientId.isBlank()) return SignInResult.Failed("This build has no sign-in identity set. See the README.")
        // The address was already validated on screen; it is checked again here, where it is used.
        val server = (ServerUrl.normalize(origin) as? ServerUrl.Result.Valid)?.origin
            ?: return SignInResult.Failed("That address isn't valid.")

        // Fresh, single-use values for this attempt only. They live in these locals and nowhere else.
        val verifier = OAuth.randomToken()
        val state = OAuth.randomToken()
        val startedAt = clock.instant()

        val reply = withTimeoutOrNull(OAuth.REQUEST_LIFETIME.toMillis()) {
            authorizer.authorize(OAuth.authorizeUrl(server, state), clientId, verifier)
        } ?: return SignInResult.Expired

        val response = when (reply) {
            is PhoneAuthResult.Response -> reply
            PhoneAuthResult.PhoneUnavailable -> return SignInResult.PhoneUnavailable
            PhoneAuthResult.Unsupported -> return SignInResult.Failed("This watch can't open sign-in on a phone.")
            PhoneAuthResult.Failed -> return SignInResult.Failed("Sign-in couldn't be started. Try again.")
        }
        if (Duration.between(startedAt, clock.instant()) > OAuth.REQUEST_LIFETIME) return SignInResult.Expired

        val code = when (val checked = OAuth.validateResponse(response.responseUrl, response.redirectUrl, state)) {
            is OAuth.Response.Code -> checked.code
            OAuth.Response.Denied -> return SignInResult.Cancelled
            is OAuth.Response.Invalid ->
                // The detail describes the reply's shape only; it holds no code, state or address.
                return SignInResult.Failed("The sign-in reply didn't match this request. Try again.\n\nDetails: ${checked.detail}.")
        }

        val tokens = when (val result = api.exchangeCode(server, clientId, code, verifier)) {
            is TokenOutcome.Ok -> result
            TokenOutcome.Rejected -> return SignInResult.Failed("Home Assistant didn't accept the sign-in. Try again.")
            TokenOutcome.ProxyAuth ->
                return SignInResult.Failed("You signed in on the phone, but something in front of Home Assistant blocked the watch.")
            TokenOutcome.Offline ->
                return SignInResult.Failed("You signed in on the phone, but the watch couldn't reach Home Assistant.")
        }
        val refreshToken = tokens.refreshToken
            ?: return SignInResult.Failed("Home Assistant didn't complete the sign-in. Try again.")

        // The new sign-in replaces whatever was there. The old one is revoked where it was issued.
        val previous = tokenMutex.withLock {
            val old = loadTokens()
            saveTokens(StoredTokens(server, refreshToken, tokens.accessToken, clock.instant().plus(tokens.expiresIn)))
            old
        }
        if (previous != null) api.revoke(previous.origin, previous.refreshToken)

        val before = store.read()
        val session = store.update {
            // A different server's data must never be shown under the new one.
            if (it.server == server) it.copy(readIssue = null)
            else Session(server = server, syncEnabled = it.syncEnabled, tileInstalled = it.tileInstalled)
        }
        loadMutex.withLock { loaded = true }
        publish(session)
        if (before.server != server) onServerChanged()
        onSyncStateChanged()

        // Test the connection straight away, with the watch's own network.
        return if (refresh().readIssue == ReadIssue.MISSING_PACKAGE) SignInResult.SignedInMissingPackage else SignInResult.Success
    }

    override suspend fun disconnect(): DisconnectResult {
        val previous = tokenMutex.withLock { loadTokens().also { clearTokens() } }
        // Local state goes first and unconditionally, so it is gone even with no network.
        val cleared = store.update { Session(syncEnabled = it.syncEnabled, tileInstalled = it.tileInstalled) }
        loadMutex.withLock { loaded = true }
        publish(cleared)
        onServerChanged()
        onSyncStateChanged()

        val revoked = previous == null || api.revoke(previous.origin, previous.refreshToken)
        return if (revoked) DisconnectResult.CLEAN else DisconnectResult.REVOCATION_UNCONFIRMED
    }

    companion object {
        /** Refresh a little early so a token never expires mid-request. */
        private val EXPIRY_MARGIN: Duration = Duration.ofSeconds(60)
    }
}
