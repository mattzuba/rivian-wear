package dev.zuba.rivian

import android.app.Application
import androidx.compose.runtime.Composable
import dev.zuba.rivian.data.DataStoreAccentStore
import dev.zuba.rivian.data.DataStoreTapTokenStore
import dev.zuba.rivian.demo.DataStoreDemoSettingsStore
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoScreen
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The demo build's wiring. Each flavor supplies its own `Flavor` object with this shape;
 * shared code never knows which one it got.
 */
object Flavor {
    /** Shown on screens so sample data is never mistaken for a real vehicle. */
    const val BANNER: String = "Demo data"

    /** Label of the flavor's extra settings entry. */
    const val EXTRA_SETTINGS_LABEL: String = "Demo scenarios"

    /** The demo fills in an example address so the mock setup can be walked through without typing. */
    val SETUP_PREFILL: String? = "https://ha.example.org"

    private var backend: DemoBackend? = null

    fun createContainer(app: Application): AppContainer {
        val clock = Clock.systemUTC()
        val demo = DemoBackend(clock, DataStoreDemoSettingsStore(app)).also { backend = it }
        return AppContainer(
            appContext = app,
            repository = demo,
            session = demo,
            security = demo,
            tokens = DataStoreTapTokenStore(app),
            clock = clock,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            accents = DataStoreAccentStore(app),
        )
    }

    @Composable
    fun ExtraSettingsScreen(container: AppContainer) {
        backend?.let { DemoScreen(it, container) }
    }
}
