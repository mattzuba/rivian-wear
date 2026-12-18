package dev.zuba.rivian.data.ha

import android.content.Context
import androidx.core.net.toUri
import androidx.wear.phone.interactions.authentication.CodeChallenge
import androidx.wear.phone.interactions.authentication.CodeVerifier
import androidx.wear.phone.interactions.authentication.OAuthRequest
import androidx.wear.phone.interactions.authentication.OAuthResponse
import androidx.wear.phone.interactions.authentication.RemoteAuthClient
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

sealed interface PhoneAuthResult {
    /** The phone's browser came back. [redirectUrl] is the exact address our request asked it to return to. */
    data class Response(val responseUrl: String, val redirectUrl: String) : PhoneAuthResult
    data object PhoneUnavailable : PhoneAuthResult
    data object Unsupported : PhoneAuthResult
    data object Failed : PhoneAuthResult
}

/** Hands the sign-in page to the paired phone's browser and waits for it to come back. */
fun interface PhoneAuthorizer {
    /**
     * @param authorizeUrl the server's sign-in page, already carrying our `state`
     * @param codeVerifier the PKCE secret; only its SHA-256 challenge is sent to the phone
     */
    suspend fun authorize(authorizeUrl: String, clientId: String, codeVerifier: String): PhoneAuthResult
}

/**
 * The Wear OS system flow: the watch asks the paired phone to open a URL in its browser, and
 * the result returns through `https://wear.googleapis.com/3p_auth/<this app's package>`.
 * There is no phone app of ours involved, and the watch never sees the user's password.
 */
class RemoteAuthPhoneAuthorizer(private val context: Context) : PhoneAuthorizer {

    override suspend fun authorize(authorizeUrl: String, clientId: String, codeVerifier: String): PhoneAuthResult =
        withContext(Dispatchers.Main.immediate) {
            val client = RemoteAuthClient.create(context)
            try {
                suspendCancellableCoroutine { continuation ->
                    val callback = object : RemoteAuthClient.Callback() {
                        override fun onAuthorizationResponse(request: OAuthRequest, response: OAuthResponse) {
                            val url = response.responseUrl
                            val result = when {
                                response.errorCode == RemoteAuthClient.ERROR_PHONE_UNAVAILABLE -> PhoneAuthResult.PhoneUnavailable
                                response.errorCode == RemoteAuthClient.ERROR_UNSUPPORTED -> PhoneAuthResult.Unsupported
                                url == null -> PhoneAuthResult.Failed
                                else -> PhoneAuthResult.Response(url.toString(), request.redirectUrl)
                            }
                            if (continuation.isActive) continuation.resume(result)
                        }

                        override fun onAuthorizationError(request: OAuthRequest, errorCode: Int) {
                            val result = when (errorCode) {
                                RemoteAuthClient.ERROR_PHONE_UNAVAILABLE -> PhoneAuthResult.PhoneUnavailable
                                RemoteAuthClient.ERROR_UNSUPPORTED -> PhoneAuthResult.Unsupported
                                else -> PhoneAuthResult.Failed
                            }
                            if (continuation.isActive) continuation.resume(result)
                        }
                    }
                    try {
                        val request = OAuthRequest.Builder(context)
                            .setAuthProviderUrl(authorizeUrl.toUri())
                            .setClientId(clientId)
                            .setCodeChallenge(CodeChallenge(CodeVerifier(codeVerifier)))
                            .build()
                        client.sendAuthorizationRequest(request, context.mainExecutor, callback)
                    } catch (_: RuntimeException) {
                        if (continuation.isActive) continuation.resume(PhoneAuthResult.Failed)
                    }
                }
            } finally {
                // Closing drops the outstanding request, so a cancelled sign-in can never complete later.
                client.close()
            }
        }
}
