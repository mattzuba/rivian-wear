package dev.zuba.rivian.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.zuba.rivian.NavHint
import dev.zuba.rivian.container

/**
 * The app's single, exported activity. An incoming intent can only choose which screen
 * opens. Sending a command always takes a press on a button drawn by this app.
 */
class MainActivity : ComponentActivity() {

    /** The hint plus a counter, so the same hint arriving twice still navigates. */
    private var request by mutableStateOf(NavRequest(NavHint.Details, 0))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // After a restore, the original intent is not replayed as a new request: we land on details.
        request = NavRequest(if (savedInstanceState == null) NavHint.from(intent) else NavHint.Details, 0)
        setContent { RivianWearApp(container, request) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        request = NavRequest(NavHint.from(intent), request.serial + 1)
    }
}

data class NavRequest(val hint: NavHint, val serial: Int)
