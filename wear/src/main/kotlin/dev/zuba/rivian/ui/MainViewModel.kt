package dev.zuba.rivian.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zuba.rivian.AppContainer
import dev.zuba.rivian.domain.BlockReason
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.PressOutcome
import dev.zuba.rivian.domain.SendResult
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Feeds the Compose screens the same view state the tile draws. */
class MainViewModel(private val container: AppContainer) : ViewModel() {

    /** Re-evaluates time-based staleness while a screen is open. */
    private val ticker = flow {
        while (true) {
            emit(Unit)
            delay(30_000)
        }
    }
    private val recompute = MutableStateFlow(0)

    val state: StateFlow<VehicleViewState> =
        combine(container.repository.data, container.coordinator.status, ticker, recompute) { data, status, _, _ ->
            ViewStateReducer.reduce(
                data, status, container.clock.instant(), container.security.isSecuredAndUnlocked(), container.timeFormatter(),
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            ViewStateReducer.reduce(
                container.repository.data.value, container.coordinator.status.value, container.clock.instant(),
                container.security.isSecuredAndUnlocked(), container.timeFormatter(),
            ),
        )

    val commandStatus: StateFlow<CommandStatus> = container.coordinator.status

    private val _working = MutableStateFlow(false)
    /** A read or a press is in progress; buttons should not accept another press. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    /** One-line feedback about the last press, e.g. that the status changed underneath it. */
    val message: StateFlow<String?> = _message.asStateFlow()

    /** An explicit foreground read: opening a screen or pressing Refresh. Never sends anything. */
    fun refresh() {
        if (_working.value) return
        _working.value = true
        viewModelScope.launch {
            try {
                container.coordinator.freshCheck()
                recompute.value++
            } finally {
                _working.value = false
            }
        }
    }

    /**
     * Called only from a button's onClick. Runs in the app scope so that leaving the screen
     * mid-request cannot leave a command half-tracked.
     */
    fun press(control: ControlId, action: VehicleAction, confirmed: Boolean) {
        if (_working.value) return
        _working.value = true
        _message.value = null
        viewModelScope.launch {
            try {
                val outcome = container.scope.async { container.coordinator.press(control, action, confirmed) }.await()
                _message.value = when (outcome) {
                    is PressOutcome.Dispatched -> null
                    PressOutcome.StateChanged -> "Status changed. Check it and choose again."
                    is PressOutcome.Blocked -> when (outcome.reason) {
                        BlockReason.BUSY -> "Still working on the last request."
                        BlockReason.DEVICE_NOT_SECURE -> "Set a screen lock and unlock the watch first."
                        BlockReason.NEEDS_CONFIRMATION -> "Confirm on the watch first."
                    }
                    is PressOutcome.NotSent -> when (val result = outcome.result) {
                        is SendResult.Rejected -> "Not sent: ${result.reason}"
                        else -> "Not sent. Home Assistant is offline."
                    }
                }
                recompute.value++
            } finally {
                _working.value = false
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}
