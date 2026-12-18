package dev.zuba.rivian

import android.content.Intent
import dev.zuba.rivian.domain.ControlId

/**
 * Where an incoming intent wants the app to open. This is the complete vocabulary the
 * exported activity understands: a screen, and for confirmations which control. It can
 * never name an action, so no intent can cause a command by itself.
 */
sealed interface NavHint {
    data object Details : NavHint
    data object Setup : NavHint
    data class Confirm(val control: ControlId) : NavHint

    companion object {
        const val EXTRA_DEST = "dest"
        const val EXTRA_CONTROL = "control"
        const val DEST_DETAILS = "details"
        const val DEST_SETUP = "setup"
        const val DEST_CONFIRM = "confirm"

        fun from(intent: Intent?): NavHint = parse(intent?.getStringExtra(EXTRA_DEST), intent?.getStringExtra(EXTRA_CONTROL))

        /** Anything unrecognized opens the read-only details screen. */
        fun parse(dest: String?, control: String?): NavHint = when (dest) {
            DEST_SETUP -> Setup
            DEST_CONFIRM -> ControlId.entries.firstOrNull { it.name == control }?.let(::Confirm) ?: Details
            else -> Details
        }
    }
}
