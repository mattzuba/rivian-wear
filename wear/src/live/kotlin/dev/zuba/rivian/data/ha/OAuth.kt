package dev.zuba.rivian.data.ha

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64

/** The pure parts of the OAuth 2.0 authorization-code flow with PKCE. No Android, no network. */
object OAuth {

    /** Home Assistant authorization codes last ten minutes; so does one of our requests. */
    val REQUEST_LIFETIME: Duration = Duration.ofMinutes(10)

    private val random = SecureRandom()

    /** 32 random bytes as 43 URL-safe characters: valid both as a PKCE verifier and as `state`. */
    fun randomToken(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * The sign-in page on the confirmed server, carrying only `state`. The Wear library adds
     * the client ID, the redirect address and the PKCE challenge.
     */
    fun authorizeUrl(origin: String, state: String): String =
        "$origin/auth/authorize?state=${URLEncoder.encode(state, Charsets.UTF_8)}"

    sealed interface Response {
        data class Code(val code: String) : Response
        /** The user declined, or the server reported an error. */
        data object Denied : Response
        /**
         * Not the answer to our request. [detail] describes only the shape of what arrived
         * (which part differed, lengths, field names). It never contains the code, the
         * state, or any address, so it is safe to show on screen.
         */
        data class Invalid(val reason: Reason, val detail: String) : Response
    }

    enum class Reason { UNREADABLE, WRONG_ADDRESS, STATE_MISSING, STATE_REPEATED, STATE_DIFFERENT, CODE_MISSING, CODE_REPEATED }

    /**
     * Checks that [responseUrl] really is the answer to the request we made: delivered for the
     * redirect address we asked for, and carrying our own single-use [expectedState].
     *
     * The reply does not come back under the web address itself. Google's page at
     * `https://wear.googleapis.com/3p_auth/<package>` forwards it to the phone's companion app
     * under that app's own link scheme (`com.google.android.wear:/3p_auth/<package>?...` for
     * Google's companion; other makers' companions use their own), and that is the address
     * the watch is given. So:
     *  - the path, which names this app's package, must match exactly in every case;
     *  - a web address must be the exact https redirect;
     *  - an app-link scheme is accepted, because it is only the phone-to-watch hop.
     * What ties a reply to this request is the single-use state, and the PKCE verifier makes
     * the code useless to anyone else.
     */
    fun validateResponse(responseUrl: String, expectedRedirect: String, expectedState: String): Response {
        val response = runCatching { URI(responseUrl) }.getOrNull()
            ?: return Response.Invalid(Reason.UNREADABLE, "the reply was not a readable web address")
        val redirect = runCatching { URI(expectedRedirect) }.getOrNull()?.takeIf { expectedRedirect.isNotBlank() }
            ?: return Response.Invalid(Reason.WRONG_ADDRESS, "this request had no return address")

        val scheme = response.scheme?.lowercase()
        val viaAppLink = scheme != null && scheme != "https" && scheme != "http"
        val differing = buildList {
            if (redirect.scheme != "https" || redirect.path.isNullOrEmpty()) add("requested address")
            if (scheme == null) add("scheme (none)")
            if (!viaAppLink) {
                if (scheme != null && scheme != "https") add("scheme")
                if (response.host != redirect.host) add("host")
                if (response.port != redirect.port) add("port")
            }
            if (response.path != redirect.path) {
                add(if (response.path == redirect.path + "/") "path (extra trailing slash)" else "path")
            }
            if (response.userInfo != null) add("user info")
        }
        if (differing.isNotEmpty()) {
            // A scheme is the companion app's public link name, not an address or a secret.
            val via = if (viaAppLink) "; app link: ${scheme.take(40).filter { it.isLetterOrDigit() || it in ".+-" }}" else ""
            return Response.Invalid(Reason.WRONG_ADDRESS, "the return address differed in: ${differing.joinToString(", ")}$via")
        }

        val query = parseQuery(response.rawQuery)
        val shape = "fields: ${fieldNames(query)}; fragment: ${if (response.rawFragment.isNullOrEmpty()) "no" else "yes"}"
        val states = query["state"].orEmpty()
        // Constant-time comparison is not needed: state is single-use and never a secret from the user.
        when {
            states.isEmpty() -> return Response.Invalid(Reason.STATE_MISSING, "no state came back; $shape")
            states.size > 1 -> return Response.Invalid(Reason.STATE_REPEATED, "state came back ${states.size} times; $shape")
            states.single() != expectedState -> {
                val got = states.single()
                val relation = when {
                    got.isEmpty() -> "empty"
                    got.startsWith(expectedState) -> "starts with ours"
                    got.endsWith(expectedState) -> "ends with ours"
                    expectedState in got -> "contains ours"
                    got.equals(expectedState, ignoreCase = true) -> "same letters, different case"
                    else -> "unrelated"
                }
                return Response.Invalid(
                    Reason.STATE_DIFFERENT,
                    "state differed: sent ${expectedState.length} characters, got ${got.length}, $relation; $shape",
                )
            }
        }
        if (query.containsKey("error")) return Response.Denied
        val codes = query["code"].orEmpty()
        return when {
            codes.size > 1 -> Response.Invalid(Reason.CODE_REPEATED, "code came back ${codes.size} times; $shape")
            codes.isEmpty() || codes.single().isEmpty() -> Response.Invalid(Reason.CODE_MISSING, "no code came back; $shape")
            else -> Response.Code(codes.single())
        }
    }

    /** Field names only, cleaned and capped, so nothing a field carries can leak through them. */
    private fun fieldNames(query: Map<String, List<String>>): String =
        if (query.isEmpty()) "none"
        else query.keys.take(8).joinToString(", ") { name ->
            name.take(16).map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '?' }.joinToString("")
        }

    private fun parseQuery(rawQuery: String?): Map<String, List<String>> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        return rawQuery.split('&').filter { it.isNotEmpty() }.groupBy(
            { runCatching { URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) }.getOrDefault("?") },
            { runCatching { URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) }.getOrDefault("") },
        )
    }
}
