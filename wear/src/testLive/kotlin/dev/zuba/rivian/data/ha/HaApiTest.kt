package dev.zuba.rivian.data.ha

import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.Headers.Companion.headersOf
import org.junit.After
import org.junit.Before
import org.junit.Test

class HaApiTest {

    private val ha = FakeHa()
    private val api = HaApi(TestTls.client())

    @Before fun setUp() {
        ha.start()
        ha.accessTokens += "good"
        ha.refreshTokens += "refresh-good"
    }

    @After fun tearDown() = ha.stop()

    private fun read(token: String = "good") = runBlocking { api.readSnapshot(ha.origin, token) }

    @Test fun `a read is exactly one GET of the fixed entity with the bearer token`() {
        val outcome = read()
        assertThat(outcome).isInstanceOf(ReadOutcome.Ok::class.java)
        assertThat((outcome as ReadOutcome.Ok).snapshot.batteryPct).isEqualTo(76)

        assertThat(ha.requests).hasSize(1)
        val request = ha.requests.single()
        assertThat(request.method).isEqualTo("GET")
        assertThat(request.url.encodedPath).isEqualTo("/api/states/sensor.rivian_watch_snapshot")
        assertThat(request.url.query).isNull()
        assertThat(request.headers["Authorization"]).isEqualTo("Bearer good")
    }

    @Test fun `each kind of failure is told apart`() {
        ha.snapshot = json(404, Fixtures.ENTITY_NOT_FOUND)
        assertThat(read()).isEqualTo(ReadOutcome.MissingPackage)
        ha.snapshot = json(429, """{"message":"Too many requests"}""")
        assertThat(read()).isEqualTo(ReadOutcome.RateLimited)
        ha.snapshot = json(500, """{"message":"Server error"}""")
        assertThat(read()).isEqualTo(ReadOutcome.Offline)
        ha.snapshot = json(502, "")
        assertThat(read()).isEqualTo(ReadOutcome.Offline)
        ha.snapshot = json(200, """{"unexpected":true}""")
        assertThat(read()).isEqualTo(ReadOutcome.BadResponse)
        ha.snapshot = json(200, "not json at all")
        assertThat(read()).isEqualTo(ReadOutcome.BadResponse)
        ha.snapshot = json(204, "")
        assertThat(read()).isEqualTo(ReadOutcome.BadResponse)
        assertThat(read("wrong")).isEqualTo(ReadOutcome.Unauthorized)
    }

    @Test fun `a login page or block from a proxy is not mistaken for Home Assistant`() {
        // The classic case: "200 OK" with an HTML sign-in form.
        ha.intercept = html(200)
        assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
        // HTML mislabelled as JSON is still HTML.
        ha.intercept = json(200, Fixtures.PROXY_LOGIN_PAGE)
        assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
        ha.intercept = html(401)
        assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
        ha.intercept = html(403)
        assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
        ha.intercept = json(403, """{"message":"Forbidden"}""")
        assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
        ha.intercept = html(404)
        assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
    }

    @Test fun `a redirect is never followed, so the token is never sent to another host`() {
        val elsewhere = FakeHa().start()
        try {
            for (code in listOf(301, 302, 303, 307, 308)) {
                ha.intercept = MockResponse(code, headersOf("Location", "${elsewhere.origin}${HaApi.SNAPSHOT_PATH}"), "")
                assertThat(read()).isEqualTo(ReadOutcome.ProxyAuth)
            }
            assertThat(ha.requests).hasSize(5)
            assertThat(elsewhere.requests).isEmpty()

            // The same holds for the token endpoint, which carries the refresh token.
            val outcome = runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }
            assertThat(outcome).isEqualTo(TokenOutcome.ProxyAuth)
            assertThat(elsewhere.requests).isEmpty()
        } finally {
            elsewhere.stop()
        }
    }

    @Test fun `an unreachable server is offline, and nothing is retried`() {
        val origin = ha.origin
        ha.stop()
        assertThat(runBlocking { api.readSnapshot(origin, "good") }).isEqualTo(ReadOutcome.Offline)
        assertThat(runBlocking { api.refresh(origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.Offline)
        assertThat(runBlocking { api.revoke(origin, "refresh-good") }).isFalse()
    }

    @Test fun `a server error is asked once and not again`() {
        ha.snapshot = json(503, "")
        read()
        assertThat(ha.requests).hasSize(1)
    }

    @Test fun `plain http is refused before any request is made`() {
        val origin = "http://localhost:${ha.server.port}"
        assertThat(runBlocking { api.readSnapshot(origin, "good") }).isEqualTo(ReadOutcome.Offline)
        assertThat(runBlocking { api.refresh(origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.Offline)
        assertThat(runBlocking { api.exchangeCode(origin, CLIENT, "code", "verifier") }).isEqualTo(TokenOutcome.Offline)
        assertThat(runBlocking { api.revoke(origin, "refresh-good") }).isFalse()
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `an untrusted certificate is refused`() {
        // The default client trusts only real certificate authorities, not the test certificate.
        val strict = HaApi()
        assertThat(runBlocking { strict.readSnapshot(ha.origin, "good") }).isEqualTo(ReadOutcome.Offline)
        assertThat(ha.requests).isEmpty()
    }

    @Test fun `the code exchange is form encoded with the same client and the PKCE verifier`() {
        val code = ha.issueCode(CLIENT, "the-verifier")
        val outcome = runBlocking { api.exchangeCode(ha.origin, CLIENT, code, "the-verifier") }

        assertThat(outcome).isInstanceOf(TokenOutcome.Ok::class.java)
        outcome as TokenOutcome.Ok
        assertThat(outcome.refreshToken).isNotNull()
        assertThat(outcome.expiresIn).isEqualTo(Duration.ofSeconds(1800))

        val request = ha.requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.url.encodedPath).isEqualTo("/auth/token")
        assertThat(request.headers["Content-Type"]).startsWith("application/x-www-form-urlencoded")
        assertThat(request.headers["Authorization"]).isNull()
        val body = request.body!!.utf8()
        assertThat(body).contains("grant_type=authorization_code")
        assertThat(body).contains("code=$code")
        assertThat(body).contains("code_verifier=the-verifier")
        assertThat(body).contains("client_id=https%3A%2F%2Fclient.example.org%2Frivian-watch")
    }

    @Test fun `a code cannot be exchanged twice or with the wrong verifier`() {
        val code = ha.issueCode(CLIENT, "the-verifier")
        assertThat(runBlocking { api.exchangeCode(ha.origin, CLIENT, code, "another-verifier") }).isEqualTo(TokenOutcome.Rejected)
        val second = ha.issueCode(CLIENT, "the-verifier")
        assertThat(runBlocking { api.exchangeCode(ha.origin, CLIENT, second, "the-verifier") }).isInstanceOf(TokenOutcome.Ok::class.java)
        assertThat(runBlocking { api.exchangeCode(ha.origin, CLIENT, second, "the-verifier") }).isEqualTo(TokenOutcome.Rejected)
    }

    @Test fun `refresh uses the refresh grant and reports a revoked token as rejected`() {
        val outcome = runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }
        assertThat(outcome).isInstanceOf(TokenOutcome.Ok::class.java)
        assertThat((outcome as TokenOutcome.Ok).refreshToken).isNull()
        val body = ha.requests.single().body!!.utf8()
        assertThat(body).contains("grant_type=refresh_token")
        assertThat(body).contains("refresh_token=refresh-good")

        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "revoked") }).isEqualTo(TokenOutcome.Rejected)
    }

    @Test fun `only Home Assistant's own OAuth error ends a sign-in`() {
        // A block that might lift later must not be treated as a dead token.
        ha.intercept = json(403, """{"error":"access_denied","error_description":"User is not allowed from this network"}""")
        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.ProxyAuth)
        ha.intercept = html(200)
        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.ProxyAuth)
        ha.intercept = MockResponse(400, headersOf("Content-Type", "text/plain"), "Bad Request")
        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.Offline)
        ha.intercept = json(500, "")
        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.Offline)
        // A success that carries no usable token is not a success.
        ha.intercept = json(200, """{"access_token":"","expires_in":1800,"token_type":"Bearer"}""")
        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.Offline)
        ha.intercept = json(200, """{"access_token":"a","expires_in":0,"token_type":"Bearer"}""")
        assertThat(runBlocking { api.refresh(ha.origin, CLIENT, "refresh-good") }).isEqualTo(TokenOutcome.Offline)
    }

    @Test fun `revoke posts the refresh token to the revoke endpoint`() {
        assertThat(runBlocking { api.revoke(ha.origin, "refresh-good") }).isTrue()
        val request = ha.requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.url.encodedPath).isEqualTo("/auth/revoke")
        assertThat(request.body!!.utf8()).isEqualTo("token=refresh-good")
        assertThat(ha.refreshTokens).doesNotContain("refresh-good")

        // A proxy page answering "200" is not a confirmation.
        ha.intercept = html(200)
        assertThat(runBlocking { api.revoke(ha.origin, "refresh-good") }).isFalse()
    }

    private companion object {
        const val CLIENT = "https://client.example.org/rivian-watch"
    }
}
