package dev.zuba.rivian.data

import android.app.KeyguardManager
import android.content.Context
import dev.zuba.rivian.domain.DeviceSecurity

/** Controls are only ever offered on a watch that has a screen lock and is currently unlocked. */
class KeyguardDeviceSecurity(context: Context) : DeviceSecurity {
    private val keyguard = context.applicationContext.getSystemService(KeyguardManager::class.java)

    override fun isSecuredAndUnlocked(): Boolean {
        val manager = keyguard ?: return false
        return manager.isDeviceSecure && !manager.isDeviceLocked
    }
}
