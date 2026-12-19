package dev.zuba.rivian.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.zuba.rivian.Flavor
import dev.zuba.rivian.domain.ServerSession
import dev.zuba.rivian.domain.ServerUrl
import dev.zuba.rivian.domain.SignInResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class SetupStep { ENTER, REVIEW, WAITING, FAILED, MISSING_PACKAGE }

/**
 * First run and reconnect: type the server address, review the exact destination, then start
 * sign-in on the paired phone with an explicit tap. Nothing leaves this screen until that tap,
 * and only [ServerSession.signIn] is ever called. In the demo build that call is simulated.
 */
@Composable
fun SetupScreen(session: ServerSession, onConnected: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(SetupStep.ENTER) }
    val field = rememberTextFieldState()
    var origin by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var failure by rememberSaveable { mutableStateOf("") }
    var signInJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()

    // Reconnecting reuses the confirmed address but still needs the explicit sign-in tap.
    LaunchedEffect(Unit) {
        if (field.text.isEmpty()) (session.server() ?: Flavor.SETUP_PREFILL)?.let { field.setTextAndPlaceCursorAtEnd(it) }
        // A sign-in that was in flight when the screen was recreated is gone: offer a fresh one.
        if (step == SetupStep.WAITING && signInJob == null) step = SetupStep.REVIEW
    }

    // Editing the address clears the previous correction.
    LaunchedEffect(field.text) { error = null }

    fun review() {
        when (val result = ServerUrl.normalize(field.text.toString())) {
            is ServerUrl.Result.Valid -> {
                origin = result.origin
                error = null
                step = SetupStep.REVIEW
            }
            is ServerUrl.Result.Invalid -> error = result.message
        }
    }

    fun startSignIn() {
        step = SetupStep.WAITING
        signInJob = scope.launch {
            when (val result = session.signIn(origin)) {
                SignInResult.Success -> onConnected()
                SignInResult.SignedInMissingPackage -> step = SetupStep.MISSING_PACKAGE
                SignInResult.PhoneUnavailable -> {
                    failure = "Your phone isn't connected. Bring it nearby and try again."
                    step = SetupStep.FAILED
                }
                SignInResult.Cancelled -> {
                    failure = "Sign-in was cancelled."
                    step = SetupStep.FAILED
                }
                SignInResult.Expired -> {
                    failure = "The sign-in request expired."
                    step = SetupStep.FAILED
                }
                is SignInResult.Failed -> {
                    failure = result.message
                    step = SetupStep.FAILED
                }
            }
        }
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (step) {
                SetupStep.ENTER -> {
                    item { Text("Home Assistant URL", style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
                    item {
                        UrlField(state = field, onDone = ::review)
                    }
                    item {
                        Text(
                            text = error ?: "The base address your watch and phone can both reach.",
                            color = if (error != null) Amber else Dim,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                    item { Button(onClick = ::review, modifier = Modifier.fillMaxWidth(), label = { Text("Continue") }) }
                }
                SetupStep.REVIEW -> {
                    item { Text("Sign in to", style = MaterialTheme.typography.titleSmall) }
                    item { Text(origin, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
                    item { Button(onClick = ::startSignIn, modifier = Modifier.fillMaxWidth(), label = { Text("Sign in on phone") }) }
                    item {
                        FilledTonalButton(onClick = { step = SetupStep.ENTER }, modifier = Modifier.fillMaxWidth(), label = { Text("Edit") })
                    }
                }
                SetupStep.WAITING -> {
                    item { Text("Continue on your phone", style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
                    item { Text(origin, color = Dim, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
                    item {
                        FilledTonalButton(
                            onClick = {
                                // Cancelling discards the pending request; a retry starts a new one.
                                signInJob?.cancel()
                                signInJob = null
                                step = SetupStep.REVIEW
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Cancel") },
                        )
                    }
                }
                SetupStep.FAILED -> {
                    item { Text("Not signed in", style = MaterialTheme.typography.titleSmall) }
                    item { Text(failure, color = Amber, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
                    item { Button(onClick = ::startSignIn, modifier = Modifier.fillMaxWidth(), label = { Text("Retry") }) }
                    item {
                        FilledTonalButton(onClick = { step = SetupStep.ENTER }, modifier = Modifier.fillMaxWidth(), label = { Text("Edit address") })
                    }
                }
                SetupStep.MISSING_PACKAGE -> {
                    item { Text("Signed in", style = MaterialTheme.typography.titleSmall) }
                    item {
                        Text(
                            text = "Home Assistant doesn't have the Rivian watch package yet. " +
                                "Follow the setup guide to add it, then refresh. You don't need to sign in again.",
                            color = Secondary,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                    item { Button(onClick = onConnected, modifier = Modifier.fillMaxWidth(), label = { Text("Done") }) }
                }
            }
        }
    }
}

/** A plain text field that opens the system keyboard. The example address is a hint, never a default. */
@Composable
private fun UrlField(state: TextFieldState, onDone: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF2E2E2C), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (state.text.isEmpty()) Text("https://ha.example.org", color = Dim, style = TextStyle(fontSize = 14.sp))
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            onKeyboardAction = { onDone() },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Home Assistant URL" },
        )
    }
}
