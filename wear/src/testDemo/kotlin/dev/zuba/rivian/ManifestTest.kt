package dev.zuba.rivian

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.tile.RivianTileService
import dev.zuba.rivian.ui.MainActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Checks the merged manifest that actually ships in the demo APK. */
@RunWith(RobolectricTestRunner::class)
class ManifestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pm: PackageManager = context.packageManager

    @Test fun `the demo build holds no network permission at all`() {
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions.orEmpty().toList()
        assertThat(requested).doesNotContain("android.permission.INTERNET")
        assertThat(requested).doesNotContain("android.permission.ACCESS_NETWORK_STATE")
        assertThat(requested).doesNotContain("android.permission.BLUETOOTH_CONNECT")
    }

    @Test fun `the tile service can only be bound by the system`() {
        val service = pm.getServiceInfo(ComponentName(context, RivianTileService::class.java), PackageManager.GET_META_DATA)
        assertThat(service.exported).isTrue()
        assertThat(service.permission).isEqualTo("com.google.android.wearable.permission.BIND_TILE_PROVIDER")
        assertThat(service.metaData.containsKey("androidx.wear.tiles.PREVIEW")).isTrue()

        val resolved = pm.queryIntentServices(
            Intent("androidx.wear.tiles.action.BIND_TILE_PROVIDER").setPackage(context.packageName), 0,
        )
        assertThat(resolved.map { it.serviceInfo.name }).containsExactly(RivianTileService::class.java.name)
    }

    @Test fun `the launcher activity is the only exported activity`() {
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES)
        val exported = info.activities.orEmpty().filter { it.exported }.map { it.name }
        assertThat(exported).containsExactly(MainActivity::class.java.name)
    }

    @Test fun `the app is declared as a non-standalone watch app with backups off`() {
        val app = pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        assertThat(app.metaData.getBoolean("com.google.android.wearable.standalone", true)).isFalse()
        assertThat(app.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP).isEqualTo(0)
    }

    @Test fun `the demo build is labelled as a demo`() {
        assertThat(context.getString(R.string.app_name)).isEqualTo("Rivian Demo")
        assertThat(context.getString(R.string.tile_label)).isEqualTo("Rivian Demo")
        assertThat(context.packageName).isEqualTo("dev.zuba.rivian.demo")
    }
}
