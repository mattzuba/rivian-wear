package dev.zuba.rivian.data.ha

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OAuthTest {

    private val redirect = "https://wear.googleapis.com/3p_auth/dev.zuba.rivian"
    private val state = "st4te-value_1"

    private fun validate(url: String) = OAuth.validateResponse(url, redirect, state)

    @Test fun `random values are long, URL-safe and never repeat`() {
        val values = List(200) { OAuth.randomToken() }
        assertThat(values.toSet()).hasSize(200)
        // 43 to 128 characters from the unreserved set is what PKCE requires of a verifier.
        for (value in values) assertThat(value).matches("[A-Za-z0-9_-]{43}")
    }

    @Test fun `the sign-in page is on the confirmed server and carries only state`() {
        assertThat(OAuth.authorizeUrl("https://ha.example.org:8123", "abc_-123"))
            .isEqualTo("https://ha.example.org:8123/auth/authorize?state=abc_-123")
    }

    @Test fun `a matching reply yields its code`() {
        assertThat(validate("$redirect?code=abc123&state=$state")).isEqualTo(OAuth.Response.Code("abc123"))
        assertThat(validate("$redirect?state=$state&code=a%2Fb")).isEqualTo(OAuth.Response.Code("a/b"))
    }

    private fun reason(url: String, redirectUrl: String = redirect): OAuth.Reason =
        (OAuth.validateResponse(url, redirectUrl, state) as OAuth.Response.Invalid).reason

    private fun detail(url: String): String = (validate(url) as OAuth.Response.Invalid).detail

    @Test fun `a wrong, missing or repeated state is rejected`() {
        assertThat(reason("$redirect?code=abc123&state=other")).isEqualTo(OAuth.Reason.STATE_DIFFERENT)
        assertThat(reason("$redirect?code=abc123")).isEqualTo(OAuth.Reason.STATE_MISSING)
        assertThat(reason("$redirect?code=abc123&state=")).isEqualTo(OAuth.Reason.STATE_DIFFERENT)
        assertThat(reason("$redirect?code=abc123&state=$state&state=other")).isEqualTo(OAuth.Reason.STATE_REPEATED)
        assertThat(reason("$redirect?code=abc123&state=${state}x")).isEqualTo(OAuth.Reason.STATE_DIFFERENT)
        assertThat(reason("$redirect?code=abc123&state=x$state")).isEqualTo(OAuth.Reason.STATE_DIFFERENT)
        assertThat(reason("$redirect?code=abc123&state=${state.uppercase()}")).isEqualTo(OAuth.Reason.STATE_DIFFERENT)
        // A reply that puts everything after # instead of ? carries no state we can accept.
        assertThat(reason("$redirect#code=abc123&state=$state")).isEqualTo(OAuth.Reason.STATE_MISSING)
    }

    @Test fun `a reply forwarded through the phone's companion app is accepted`() {
        // What a watch actually receives: Google's callback page hands the reply to the companion
        // app under its own link scheme, keeping the path that names this app.
        assertThat(validate("com.google.android.wear:/3p_auth/dev.zuba.rivian?code=abc123&state=$state"))
            .isEqualTo(OAuth.Response.Code("abc123"))
        // Other makers' companions use their own scheme.
        assertThat(validate("com.example.companion:/3p_auth/dev.zuba.rivian?code=abc123&state=$state"))
            .isEqualTo(OAuth.Response.Code("abc123"))
        assertThat(validate("com.google.android.wear:/3p_auth/dev.zuba.rivian?error=access_denied&state=$state"))
            .isEqualTo(OAuth.Response.Denied)
    }

    @Test fun `the companion form is held to the same state, code and path rules`() {
        val link = "com.google.android.wear:/3p_auth/dev.zuba.rivian"
        assertThat(reason("$link?code=abc123&state=other")).isEqualTo(OAuth.Reason.STATE_DIFFERENT)
        assertThat(reason("$link?code=abc123")).isEqualTo(OAuth.Reason.STATE_MISSING)
        assertThat(reason("$link?code=abc123&state=$state&state=$state")).isEqualTo(OAuth.Reason.STATE_REPEATED)
        assertThat(reason("$link?state=$state")).isEqualTo(OAuth.Reason.CODE_MISSING)
        val query = "?code=abc123&state=$state"
        for (url in listOf(
            "com.google.android.wear:/3p_auth/some.other.app$query",
            "com.google.android.wear:/3p_auth/dev.zuba.rivian/$query",
            "com.google.android.wear:/3p_auth/dev.zuba.rivian/extra$query",
            "com.google.android.wear:/dev.zuba.rivian$query",
            "com.google.android.wear:3p_auth/dev.zuba.rivian$query",
            "com.google.android.wear://user@host/3p_auth/dev.zuba.rivian$query",
            "/3p_auth/dev.zuba.rivian$query",
            "//wear.googleapis.com/3p_auth/dev.zuba.rivian$query",
        )) assertThat(reason(url)).isEqualTo(OAuth.Reason.WRONG_ADDRESS)
        // The request itself must have asked for an https return address.
        assertThat(reason("$link$query", redirectUrl = "http://wear.googleapis.com/3p_auth/dev.zuba.rivian"))
            .isEqualTo(OAuth.Reason.WRONG_ADDRESS)
        assertThat(detail("com.google.android.wear:/3p_auth/some.other.app$query"))
            .isEqualTo("the return address differed in: path; app link: com.google.android.wear")
    }

    @Test fun `a reply to any other web address is rejected even with the right state`() {
        val query = "?code=abc123&state=$state"
        for (url in listOf(
            "https://wear.googleapis.com/3p_auth/some.other.app$query",
            "https://evil.example.org/3p_auth/dev.zuba.rivian$query",
            "http://wear.googleapis.com/3p_auth/dev.zuba.rivian$query",
            "HTTP://wear.googleapis.com/3p_auth/dev.zuba.rivian$query",
            "https://wear.googleapis.com:8443/3p_auth/dev.zuba.rivian$query",
            "https://user@wear.googleapis.com/3p_auth/dev.zuba.rivian$query",
            "https://wear.googleapis.com/3p_auth/dev.zuba.rivian/extra$query",
            "https://wear.googleapis.com/3p_auth/dev.zuba.rivian/$query",
        )) assertThat(reason(url)).isEqualTo(OAuth.Reason.WRONG_ADDRESS)
        assertThat(reason("not a url")).isEqualTo(OAuth.Reason.UNREADABLE)
        assertThat(reason("$redirect$query", redirectUrl = "")).isEqualTo(OAuth.Reason.WRONG_ADDRESS)
    }

    @Test fun `the explanation says what differed without repeating any value`() {
        assertThat(detail("$redirect?code=abc123&state=${state}EXTRA"))
            .isEqualTo("state differed: sent 13 characters, got 18, starts with ours; fields: code, state; fragment: no")
        assertThat(detail("$redirect?code=abc123&storeToken=true"))
            .isEqualTo("no state came back; fields: code, storeToken; fragment: no")
        assertThat(detail("$redirect#code=abc123&state=$state")).isEqualTo("no state came back; fields: none; fragment: yes")
        assertThat(detail("https://other.example.org/3p_auth/dev.zuba.rivian/?code=abc123&state=$state"))
            .isEqualTo("the return address differed in: host, path (extra trailing slash)")
        assertThat(detail("$redirect?state=$state")).isEqualTo("no code came back; fields: state; fragment: no")

        // Whatever arrives, neither the code, the state nor any address is echoed back.
        val secrets = listOf("SECRETCODE", "SECRETSTATE", "secret.example.org")
        val replies = listOf(
            "$redirect?code=SECRETCODE&state=SECRETSTATE",
            "$redirect?code=SECRETCODE&code=SECRETCODE&state=$state",
            "$redirect?code=SECRETCODE&state=$state&state=SECRETSTATE",
            "https://secret.example.org/SECRETCODE?code=SECRETCODE&state=SECRETSTATE",
            "$redirect?x=SECRETCODE&y=SECRETSTATE",
            "$redirect#SECRETCODE",
            "SECRETCODE SECRETSTATE",
        )
        for (reply in replies) {
            val text = detail(reply)
            for (secret in secrets) assertThat(text).doesNotContain(secret)
        }
        // A field name is shortened and cleaned, so a value smuggled into a name cannot pass whole.
        val smuggled = detail("$redirect?a-very-long-field-name%20carrying%20a%20value=1")
        assertThat(smuggled).contains("a-very-long-fiel")
        assertThat(smuggled).doesNotContain("carrying")
    }

    @Test fun `a declined sign-in is a cancellation, and an error never yields a code`() {
        assertThat(validate("$redirect?error=access_denied&state=$state")).isEqualTo(OAuth.Response.Denied)
        assertThat(validate("$redirect?error=access_denied&code=abc123&state=$state")).isEqualTo(OAuth.Response.Denied)
        // Without our state it is not even our reply.
        assertThat(reason("$redirect?error=access_denied")).isEqualTo(OAuth.Reason.STATE_MISSING)
    }

    @Test fun `a reply without exactly one non-empty code is rejected`() {
        assertThat(reason("$redirect?state=$state")).isEqualTo(OAuth.Reason.CODE_MISSING)
        assertThat(reason("$redirect?code=&state=$state")).isEqualTo(OAuth.Reason.CODE_MISSING)
        assertThat(reason("$redirect?code=a&code=b&state=$state")).isEqualTo(OAuth.Reason.CODE_REPEATED)
    }
}
