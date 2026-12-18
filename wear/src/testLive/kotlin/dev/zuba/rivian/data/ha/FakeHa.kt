package dev.zuba.rivian.data.ha

import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/** A throwaway certificate for `localhost`, so tests exercise the same HTTPS-only path as the app. */
object TestTls {
    private val held = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    val server: HandshakeCertificates = HandshakeCertificates.Builder().heldCertificate(held).build()
    private val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
        .build()
}

fun json(code: Int, body: String) = MockResponse(code, headersOf("Content-Type", "application/json"), body)

fun html(code: Int, body: String = Fixtures.PROXY_LOGIN_PAGE) = MockResponse(code, headersOf("Content-Type", "text/html; charset=utf-8"), body)

/**
 * A small stand-in for Home Assistant's sign-in and state endpoints, behaving the way the real
 * ones are documented to: one-time codes bound to a client and PKCE verifier, half-hour access
 * tokens, refresh tokens that can be revoked.
 *
 * Its only service endpoint is the one fixed command script, and only once a test installs
 * [command]. Until then it answers as Home Assistant does for a script that does not exist.
 * Every request of any kind is kept in [requests], and every command body in [commands].
 */
class FakeHa : Dispatcher() {
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** What the snapshot endpoint returns to a request carrying a valid access token. */
    @Volatile var snapshot: MockResponse = json(200, Fixtures.R2_EXAMPLE)

    /** When set, answers every request, as a proxy in front of Home Assistant would. */
    @Volatile var intercept: MockResponse? = null

    @Volatile var expiresIn: Long = 1800

    /** The command script, given the requested command name. Null: the script is not installed. */
    @Volatile var command: ((String) -> MockResponse)? = null

    /** The `command` value of every authenticated request that reached the script endpoint. */
    val commands = CopyOnWriteArrayList<String>()

    val commandPosts: Int get() = requests.count { it.url.encodedPath == COMMAND_PATH }

    private data class PendingCode(val clientId: String, val verifier: String)

    private val codes = HashMap<String, PendingCode>()
    val refreshTokens: MutableSet<String> = HashSet()
    val accessTokens: MutableSet<String> = HashSet()
    private var counter = 0

    val origin: String get() = "https://localhost:${server.port}"

    fun start(): FakeHa {
        server.useHttps(TestTls.server.sslSocketFactory())
        server.dispatcher = this
        server.start()
        return this
    }

    fun stop() = server.close()

    /** What the browser step would do: the user signs in and Home Assistant issues a one-time code. */
    @Synchronized fun issueCode(clientId: String, verifier: String): String {
        val code = "code-${++counter}"
        codes[code] = PendingCode(clientId, verifier)
        return code
    }

    @Synchronized fun expireAccessTokens() = accessTokens.clear()

    @Synchronized fun revokeEverything() {
        accessTokens.clear()
        refreshTokens.clear()
    }

    fun paths(): List<String> = requests.map { "${it.method} ${it.url.encodedPath}" }

    fun count(path: String): Int = requests.count { it.url.encodedPath == path }

    @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        intercept?.let { return it }
        return when (request.url.encodedPath) {
            HaApi.SNAPSHOT_PATH -> {
                val bearer = request.headers["Authorization"]?.removePrefix("Bearer ")
                if (request.method != "GET") json(405, """{"message":"Method not allowed"}""")
                else if (bearer !in accessTokens) json(401, """{"message":"Unauthorized"}""")
                else snapshot
            }
            COMMAND_PATH -> {
                val bearer = request.headers["Authorization"]?.removePrefix("Bearer ")
                val handler = command
                when {
                    request.method != "POST" -> json(405, """{"message":"Method not allowed"}""")
                    bearer !in accessTokens -> json(401, """{"message":"Unauthorized"}""")
                    handler == null -> json(400, """{"message":"Service not found."}""")
                    else -> {
                        val name = org.json.JSONObject(request.body?.utf8().orEmpty()).optString("command")
                        commands += name
                        val reply = handler(name)
                        // Without ?return_response Home Assistant returns only the changed states.
                        if (request.url.query == "return_response") reply else json(200, "[]")
                    }
                }
            }
            "/auth/token" -> token(form(request))
            "/auth/revoke" -> {
                form(request)["token"]?.let(refreshTokens::remove)
                MockResponse(200)
            }
            else -> json(404, """{"message":"Not found"}""")
        }
    }

    private fun token(form: Map<String, String>): MockResponse = when (form["grant_type"]) {
        "authorization_code" -> {
            val pending = codes.remove(form["code"])
            if (pending == null || pending.clientId != form["client_id"] || pending.verifier != form["code_verifier"]) {
                json(400, """{"error":"invalid_request","error_description":"Invalid code"}""")
            } else {
                val refresh = "refresh-${++counter}".also(refreshTokens::add)
                tokens(refresh)
            }
        }
        "refresh_token" ->
            if (form["refresh_token"] in refreshTokens && !form["client_id"].isNullOrEmpty()) tokens(null)
            else json(400, """{"error":"invalid_grant"}""")
        else -> json(400, """{"error":"unsupported_grant_type"}""")
    }

    private fun tokens(refresh: String?): MockResponse {
        val access = "access-${++counter}".also(accessTokens::add)
        val refreshPart = if (refresh != null) ""","refresh_token":"$refresh"""" else ""
        return json(200, """{"access_token":"$access","expires_in":$expiresIn,"token_type":"Bearer"$refreshPart}""")
    }

    companion object {
        const val COMMAND_PATH = "/api/services/script/rivian_watch_command"

        /** What the script answers through `?return_response`. */
        fun verdict(result: String, reason: String? = null): MockResponse {
            val reasonPart = if (reason != null) ",\"reason\":\"$reason\"" else ""
            return json(200, """{"changed_states":[],"service_response":{"result":"$result"$reasonPart}}""")
        }
    }

    private fun form(request: RecordedRequest): Map<String, String> =
        request.body?.utf8().orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            java.net.URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to
                java.net.URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8)
        }
}

/** A token vault that lives only for one test. */
class MemoryVault : TokenVault {
    private var tokens: StoredTokens? = null
    @Synchronized override fun load(): StoredTokens? = tokens
    @Synchronized override fun save(tokens: StoredTokens) { this.tokens = tokens }
    @Synchronized override fun clear() { tokens = null }
}
