package dev.zuba.rivian

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.ui.MainActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Checks the merged manifest that actually ships in the live APK. */
@RunWith(RobolectricTestRunner::class)
class LiveManifestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pm: PackageManager = context.packageManager

    @Test fun `the live build may use the network but never in cleartext`() {
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertThat(info.requestedPermissions.orEmpty().toList()).contains("android.permission.INTERNET")
        val app = context.applicationInfo
        assertThat(app.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC).isEqualTo(0)
    }

    @Test fun `it asks for nothing sensitive`() {
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions.orEmpty().toList()
        for (unwanted in listOf(
            "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.BLUETOOTH_CONNECT", "android.permission.READ_CONTACTS",
            "android.permission.BODY_SENSORS", "android.permission.RECORD_AUDIO",
        )) assertThat(requested).doesNotContain(unwanted)
    }

    @Test fun `app data is excluded from backup`() {
        assertThat(context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP).isEqualTo(0)
    }

    @Test fun `the app declares that first sign-in needs a paired phone`() {
        val app = pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        assertThat(app.metaData.containsKey("com.google.android.wearable.standalone")).isTrue()
        assertThat(app.metaData.getBoolean("com.google.android.wearable.standalone", true)).isFalse()
    }

    @Test fun `the only exported activity is the navigation-hint entry point`() {
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES)
        val exported = info.activities.orEmpty().filter { it.exported }.map { it.name }
        assertThat(exported).containsExactly(MainActivity::class.java.name)
    }

    @Test fun `a build made without asking for commands cannot send any`() {
        // Tests run on the default build. Commands need -PrivianCommands=true, the watch's own
        // switch, and Home Assistant's allowed_actions; this pins the first of the three to off.
        assertThat(BuildConfig.COMMANDS_AVAILABLE).isFalse()
    }

    @Test fun `the sign-in callback uses this app's own package, not another app's identity`() {
        assertThat(context.packageName).isEqualTo("dev.zuba.rivian")
        assertThat(BuildConfig.OAUTH_CLIENT_ID).doesNotContain("home-assistant.io")
        // The default identity is this app's own Wear OS callback address. If the application ID
        // ever changes, the two must change together or Home Assistant will refuse the sign-in.
        if (BuildConfig.OAUTH_CLIENT_ID.startsWith("https://wear.googleapis.com/")) {
            assertThat(BuildConfig.OAUTH_CLIENT_ID).isEqualTo("https://wear.googleapis.com/3p_auth/${context.packageName}")
        }
    }
}
