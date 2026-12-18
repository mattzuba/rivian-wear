package dev.zuba.rivian.domain

import java.net.URI
import java.net.URISyntaxException

/** Validates what the user typed and reduces it to the HTTPS origin sign-in will use. */
object ServerUrl {

    sealed interface Result {
        /** [origin] is `https://host[:port]` with no trailing slash, shown to the user for confirmation. */
        data class Valid(val origin: String) : Result
        data class Invalid(val message: String) : Result
    }

    fun normalize(input: String): Result {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return Result.Invalid("Enter your Home Assistant address.")
        if (trimmed.any { it.isWhitespace() }) return Result.Invalid("Remove the spaces from the address.")

        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = try {
            URI(withScheme)
        } catch (_: URISyntaxException) {
            return Result.Invalid("That doesn't look like a web address.")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme == "http") return Result.Invalid("Use https://. Plain http isn't supported.")
        if (scheme != "https") return Result.Invalid("The address must start with https://.")
        if (uri.rawUserInfo != null) return Result.Invalid("Remove the username or password from the address.")
        val host = uri.host?.lowercase()?.trimEnd('.')
        if (host.isNullOrEmpty()) return Result.Invalid("That doesn't look like a web address.")
        if (uri.rawFragment != null) return Result.Invalid("Remove everything after # from the address.")
        if (uri.rawQuery != null) return Result.Invalid("Remove everything after ? from the address.")
        val path = uri.rawPath.orEmpty()
        if (path.isNotEmpty() && path != "/") {
            return Result.Invalid("Enter only the base address, without ${path.take(12)}.")
        }
        val port = uri.port
        if (port == 0 || port > 65535) return Result.Invalid("That port number isn't valid.")
        // Keep an explicit port exactly as typed; add none when it was omitted.
        val hostPart = if (host.contains(':')) "[$host]" else host
        return Result.Valid(if (port == -1) "https://$hostPart" else "https://$hostPart:$port")
    }
}

/** Result of one phone-assisted sign-in attempt. */
sealed interface SignInResult {
    data object Success : SignInResult
    /** Signed in, but the Home Assistant package entities were not found. Offer setup help, not another login. */
    data object SignedInMissingPackage : SignInResult
    data object PhoneUnavailable : SignInResult
    data object Cancelled : SignInResult
    data object Expired : SignInResult
    data class Failed(val message: String) : SignInResult
}

enum class DisconnectResult {
    /** Nothing was left behind on the server. */
    CLEAN,
    /** Local data is gone, but the server could not be reached to revoke access. */
    REVOCATION_UNCONFIRMED,
}

/** The confirmed server and the sign-in tied to it. */
interface ServerSession {
    /** The confirmed HTTPS origin, or null when not set up. */
    suspend fun server(): String?

    /** Starts sign-in on the paired phone for exactly this origin. Cancelling the coroutine cancels the request. */
    suspend fun signIn(origin: String): SignInResult

    /**
     * Clears the server, credentials and cached vehicle data. Local data is always cleared, even
     * offline; the result says whether Home Assistant confirmed it revoked this watch's access.
     */
    suspend fun disconnect(): DisconnectResult
}
