package dev.zuba.rivian

import android.app.Application
import androidx.compose.runtime.Composable
import dev.zuba.rivian.data.DataStoreAccentStore
import dev.zuba.rivian.data.DataStoreTapTokenStore
import dev.zuba.rivian.data.KeyguardDeviceSecurity
import dev.zuba.rivian.data.ha.DataStoreSessionStore
import dev.zuba.rivian.data.ha.FileTokenVault
import dev.zuba.rivian.data.ha.HaApi
import dev.zuba.rivian.data.ha.KeystoreSecretBox
import dev.zuba.rivian.data.ha.LiveBackend
import dev.zuba.rivian.data.ha.RemoteAuthPhoneAuthorizer
import dev.zuba.rivian.data.ha.SessionObservationStore
import dev.zuba.rivian.sync.WorkManagerObservationKeeper
import dev.zuba.rivian.sync.WorkManagerSync
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The live build's wiring: the user's own Home Assistant, at the address they confirm on the
 * watch. No server address, account or vehicle identifier is compiled in.
 */
object Flavor {
    /** Real data carries no banner. */
    val BANNER: String? = null

    val EXTRA_SETTINGS_LABEL: String? = null

    /** The address field starts empty; the example is only ever a hint. */
    val SETUP_PREFILL: String? = null

    fun createContainer(app: Application): AppContainer {
        val clock = Clock.systemUTC()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val store = DataStoreSessionStore(app)
        val tokens = DataStoreTapTokenStore(app)
        lateinit var container: AppContainer
        lateinit var sync: WorkManagerSync

        val backend = LiveBackend(
            api = HaApi(),
            // noBackupFilesDir is never included in a backup or a device transfer.
            vault = FileTokenVault(File(app.noBackupFilesDir, "ha_sign_in"), KeystoreSecretBox()),
            store = store,
            authorizer = RemoteAuthPhoneAuthorizer(app),
            clientId = BuildConfig.OAUTH_CLIENT_ID,
            clock = clock,
            scope = scope,
            onServerChanged = {
                // Nothing issued for the previous server may survive it.
                container.coordinator.reset()
                tokens.clear()
            },
            onSyncStateChanged = { sync.reconcile() },
            commandsAvailable = BuildConfig.COMMANDS_AVAILABLE,
        )
        sync = WorkManagerSync(app, store, backend::hasSignIn, scope)
        container = AppContainer(
            appContext = app,
            repository = backend,
            session = backend,
            security = KeyguardDeviceSecurity(app),
            tokens = tokens,
            clock = clock,
            scope = scope,
            sync = sync,
            commands = backend,
            observations = SessionObservationStore(store),
            keeper = WorkManagerObservationKeeper(app),
            accents = DataStoreAccentStore(app),
        )
        sync.verifyInstalled()
        scope.launch { sync.reconcile() }
        return container
    }

    @Composable
    fun ExtraSettingsScreen(container: AppContainer) = Unit
}
