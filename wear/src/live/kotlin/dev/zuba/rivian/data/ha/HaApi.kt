package dev.zuba.rivian.data.ha

import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleSnapshot
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

/** Result of one snapshot read. */
sealed interface ReadOutcome {
    data class Ok(val snapshot: VehicleSnapshot) : ReadOutcome
    /** Home Assistant itself rejected the access token. */
    data object Unauthorized : ReadOutcome
    /** A proxy or access policy answered instead of Home Assistant (login page, redirect, block). */
    data object ProxyAuth : ReadOutcome
    /** Signed in, but `sensor.rivian_watch_snapshot` does not exist. */
    data object MissingPackage : ReadOutcome
    data object RateLimited : ReadOutcome
    data object Offline : ReadOutcome
    data object BadResponse : ReadOutcome
}

/** Result of asking Home Assistant for tokens. */
sealed interface TokenOutcome {
    data class Ok(val accessToken: String, val refreshToken: String?, val expiresIn: Duration) : TokenOutcome
    /** The code or refresh token is no longer accepted. Only a new sign-in fixes this. */
    data object Rejected : TokenOutcome
    data object ProxyAuth : TokenOutcome
    data object Offline : TokenOutcome
}

/** Why Home Assistant's script declined a request. The codes are fixed by the HA package. */
enum class Refusal(val code: String) {
    NOT_ENABLED("not_enabled"),
    UNKNOWN_COMMAND("unknown_command"),
    NOT_SUPPORTED("not_supported"),
    VEHICLE_STALE("vehicle_stale"),
    NOT_PARKED("not_parked"),
    UNAVAILABLE("unavailable"),
    PROTECTED_MODE("protected_mode"),
    /** The vehicle itself says the movement is not allowed right now (obstacle, fault, busy). */
    NOT_READY("not_ready"),
    WRONG_STATE("wrong_state"),
    /** Home Assistant refused the call itself, or gave a reason this app does not know. */
    DECLINED("declined");

    companion object {
        fun fromCode(code: String?): Refusal = entries.firstOrNull { it.code == code } ?: DECLINED
    }
}

/** Result of the one request made for one explicit press. None of these is ever retried. */
sealed interface CommandOutcome {
    /** The script ran and reports it passed the request on. Not proof the vehicle acted. */
    data object Sent : CommandOutcome
    /** The script ran and found the vehicle already in the requested state. It did nothing. */
    data object NoChange : CommandOutcome
    /** The script ran and declined. Nothing reached the vehicle. */
    data class Refused(val reason: Refusal) : CommandOutcome
    /** Home Assistant rejected the access token before running anything. */
    data object Unauthorized : CommandOutcome
    /** A proxy or access policy answered instead of Home Assistant. */
    data object ProxyAuth : CommandOutcome
    data object RateLimited : CommandOutcome
    /** The request never left the watch. */
    data object NotSent : CommandOutcome
    /** The request went out but the result is unknown. Only reading can settle it. */
    data object Unknown : CommandOutcome
}

/**
 * Every network request this app can make to Home Assistant: one read, the three sign-in
 * calls, and one fixed command request. There is deliberately no generic "call a service"
 * method: the command request can only name one of the app's fourteen actions, to one script.
 *
 * Nothing here logs. URLs, codes, tokens and response bodies never leave this class except
 * as the typed results above.
 */
class HaApi(
    client: OkHttpClient = OkHttpClient(),
    callTimeout: Duration = Duration.ofSeconds(25),
    commandTimeout: Duration = COMMAND_TIMEOUT,
) {
    /** Set on a request once any part of it has been written to the connection. */
    private class Started { @Volatile var value = false }

    private val client: OkHttpClient = client.newBuilder()
        .eventListener(object : EventListener() {
            override fun requestHeadersStart(call: Call) {
                call.request().tag(Started::class.java)?.value = true
            }
        })
        // A redirect is never followed, so credentials can never be forwarded to another host.
        .followRedirects(false)
        .followSslRedirects(false)
        // One user decision is one request. Nothing is retried behind our back.
        .retryOnConnectionFailure(false)
        .connectTimeout(Duration.ofSeconds(10))
        .readTimeout(Duration.ofSeconds(15))
        .writeTimeout(Duration.ofSeconds(15))
        .callTimeout(callTimeout)
        .cache(null)
        .build()

    /**
     * The command request alone may wait longer. Home Assistant answers only once the Rivian
     * integration has finished, and for a sleeping vehicle that includes waking it. Every
     * other rule is unchanged: one request, no retry, no redirect.
     */
    private val commandClient: OkHttpClient = this.client.newBuilder()
        .readTimeout(commandTimeout)
        .callTimeout(commandTimeout)
        .build()

    suspend fun readSnapshot(origin: String, accessToken: String): ReadOutcome {
        val request = Request.Builder()
            .url(url(origin, SNAPSHOT_PATH) ?: return ReadOutcome.Offline)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .get()
            .build()
        val reply = execute(request) ?: return ReadOutcome.Offline
        return when {
            reply.code in 300..399 -> ReadOutcome.ProxyAuth
            reply.code == 401 -> if (reply.looksLikeHtml) ReadOutcome.ProxyAuth else ReadOutcome.Unauthorized
            reply.code == 403 -> ReadOutcome.ProxyAuth
            reply.code == 404 -> if (reply.looksLikeHtml) ReadOutcome.ProxyAuth else ReadOutcome.MissingPackage
            reply.code == 429 -> ReadOutcome.RateLimited
            reply.code >= 500 -> ReadOutcome.Offline
            reply.code != 200 -> ReadOutcome.BadResponse
            // A login page served with "200 OK" is a proxy, not Home Assistant.
            reply.looksLikeHtml -> ReadOutcome.ProxyAuth
            else -> SnapshotParser.parse(reply.body)?.let(ReadOutcome::Ok) ?: ReadOutcome.BadResponse
        }
    }

    /**
     * Asks the fixed script for one of the app's fixed actions. Called once per explicit press
     * and never repeated: every failure is reported as it is, and an unclear one as [CommandOutcome.Unknown].
     */
    suspend fun sendCommand(origin: String, accessToken: String, action: VehicleAction): CommandOutcome {
        val started = Started()
        val request = Request.Builder()
            .url(url(origin, COMMAND_PATH) ?: return CommandOutcome.NotSent)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .tag(Started::class.java, started)
            // The whole body: the action's fixed name. No target, service, template or value.
            .post(JSONObject().put("command", action.wire).toString().toRequestBody(JSON))
            .build()
        val reply = execute(request, COMMAND_BODY_BYTES, commandClient)
            // Only a request that was never written is known not to have arrived.
            ?: return if (started.value) CommandOutcome.Unknown else CommandOutcome.NotSent
        return when {
            reply.code in 300..399 -> CommandOutcome.ProxyAuth
            reply.code == 401 -> if (reply.looksLikeHtml) CommandOutcome.ProxyAuth else CommandOutcome.Unauthorized
            reply.code == 403 -> CommandOutcome.ProxyAuth
            reply.code == 429 -> CommandOutcome.RateLimited
            // Home Assistant validates before it runs anything: unknown script, bad data, or a
            // check the integration made before acting. Nothing was dispatched.
            reply.code == 400 || reply.code == 404 || reply.code == 405 ->
                if (reply.looksLikeHtml) CommandOutcome.ProxyAuth else CommandOutcome.Refused(Refusal.DECLINED)
            // A server error can come from a step that had already started.
            reply.code != 200 -> CommandOutcome.Unknown
            reply.looksLikeHtml -> CommandOutcome.ProxyAuth
            else -> parseCommandResult(reply.body)
        }
    }

    private fun parseCommandResult(body: String): CommandOutcome = try {
        val result = JSONObject(body).optJSONObject("service_response")
        when (result?.optString("result")) {
            "sent" -> CommandOutcome.Sent
            "no_change" -> CommandOutcome.NoChange
            "rejected" -> CommandOutcome.Refused(Refusal.fromCode(result.optString("reason")))
            // The script ran but did not say what it did (for example an older script).
            else -> CommandOutcome.Unknown
        }
    } catch (_: JSONException) {
        CommandOutcome.Unknown
    }

    /** Trades the one-time authorization code for tokens, proving possession of the PKCE verifier. */
    suspend fun exchangeCode(origin: String, clientId: String, code: String, codeVerifier: String): TokenOutcome =
        token(
            origin,
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("client_id", clientId)
                .add("code_verifier", codeVerifier)
                .build(),
        )

    suspend fun refresh(origin: String, clientId: String, refreshToken: String): TokenOutcome =
        token(
            origin,
            FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", clientId)
                .build(),
        )

    /** Asks Home Assistant to forget this watch's refresh token. True only if it answered. */
    suspend fun revoke(origin: String, refreshToken: String): Boolean {
        val request = Request.Builder()
            .url(url(origin, "/auth/revoke") ?: return false)
            .post(FormBody.Builder().add("token", refreshToken).build())
            .build()
        val reply = execute(request) ?: return false
        return reply.code == 200 && !reply.looksLikeHtml
    }

    private suspend fun token(origin: String, form: FormBody): TokenOutcome {
        val request = Request.Builder()
            .url(url(origin, "/auth/token") ?: return TokenOutcome.Offline)
            .header("Accept", "application/json")
            .post(form)
            .build()
        val reply = execute(request) ?: return TokenOutcome.Offline
        return when {
            reply.code in 300..399 || reply.looksLikeHtml -> TokenOutcome.ProxyAuth
            // Home Assistant answers 403 when this user may not sign in from here (for example a
            // local-only user away from home). That can change, so the sign-in is kept.
            reply.code == 401 || reply.code == 403 -> TokenOutcome.ProxyAuth
            // Only Home Assistant's own OAuth error means the code or token is dead for good.
            reply.code == 400 -> if (hasOAuthError(reply.body)) TokenOutcome.Rejected else TokenOutcome.Offline
            reply.code != 200 -> TokenOutcome.Offline
            else -> parseTokens(reply.body) ?: TokenOutcome.Offline
        }
    }

    private fun hasOAuthError(body: String): Boolean = try {
        JSONObject(body).optString("error").isNotEmpty()
    } catch (_: JSONException) {
        false
    }

    private fun parseTokens(body: String): TokenOutcome.Ok? = try {
        val json = JSONObject(body)
        val access = json.optString("access_token").takeIf { it.isNotEmpty() }
        val expiresIn = json.optLong("expires_in", 0L)
        if (access == null || expiresIn <= 0L || !json.optString("token_type").equals("Bearer", ignoreCase = true)) null
        else TokenOutcome.Ok(access, json.optString("refresh_token").takeIf { it.isNotEmpty() }, Duration.ofSeconds(expiresIn))
    } catch (_: JSONException) {
        null
    }

    private fun url(origin: String, path: String): String? {
        // HTTPS only, always. The manifest blocks cleartext too; this is the same rule in code.
        if (!origin.startsWith("https://")) return null
        return origin.trimEnd('/') + path
    }

    private class Reply(val code: Int, val contentType: String, val body: String) {
        val looksLikeHtml: Boolean
            get() = contentType.contains("html", ignoreCase = true) || body.trimStart().startsWith("<")
    }

    /** One request, no retries. Null means the server could not be reached or did not answer properly. */
    private suspend fun execute(
        request: Request,
        maxBodyBytes: Long = MAX_BODY_BYTES,
        client: OkHttpClient = this.client,
    ): Reply? = suspendCancellableCoroutine { continuation ->
        val call = try {
            client.newCall(request)
        } catch (_: IllegalArgumentException) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use {
                        // Bounded: a snapshot is a few hundred bytes. Anything huge is not ours.
                        val text = it.peekBody(maxBodyBytes).string()
                        Reply(it.code, it.header("Content-Type").orEmpty(), text)
                    }
                } catch (_: IOException) {
                    null
                }
                if (continuation.isActive) continuation.resume(reply)
            }
        })
    }

    companion object {
        /** The fixed, model-neutral entity this app reads. Part of the app's contract with the HA package. */
        const val SNAPSHOT_ENTITY = "sensor.rivian_watch_snapshot"
        const val SNAPSHOT_PATH = "/api/states/$SNAPSHOT_ENTITY"
        /** The fixed script this app calls. Part of the app's contract with the HA package. */
        const val COMMAND_SCRIPT = "rivian_watch_command"
        /** `return_response` asks the script for its own verdict instead of a bare "200 OK". */
        const val COMMAND_PATH = "/api/services/script/$COMMAND_SCRIPT?return_response"
        private const val MAX_BODY_BYTES = 64L * 1024
        /** The reply lists every entity that changed during the call before the verdict. */
        private const val COMMAND_BODY_BYTES = 1024L * 1024
        /**
         * The Rivian integration gives a sleeping vehicle up to 30 s to wake before it sends.
         * This outlasts that. A request cut off here is reported as unknown, never resent.
         */
        val COMMAND_TIMEOUT: Duration = Duration.ofSeconds(45)
        private val JSON = "application/json".toMediaType()
    }
}
