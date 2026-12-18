package dev.zuba.rivian.sync

import android.content.ComponentName
import android.content.Context
import androidx.wear.tiles.TileService
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.zuba.rivian.data.ha.SessionStore
import dev.zuba.rivian.domain.BackgroundSync
import dev.zuba.rivian.tile.RivianTileService
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Keeps at most one periodic, network-constrained read scheduled, and only while
 * [SyncPolicy.shouldRun] says so.
 */
class WorkManagerSync(
    context: Context,
    private val store: SessionStore,
    private val signedIn: suspend () -> Boolean,
    private val scope: CoroutineScope,
) : BackgroundSync {

    private val appContext = context.applicationContext

    // Avoids a storage write on every tile render once we know the tile is there.
    @Volatile
    private var knownInstalled = false

    override val available: Boolean = true

    override suspend fun isEnabled(): Boolean = store.read().syncEnabled

    override suspend fun setEnabled(enabled: Boolean) {
        store.update { it.copy(syncEnabled = enabled) }
        reconcile()
    }

    override fun onTileActive() {
        if (knownInstalled) return
        knownInstalled = true
        scope.launch { setInstalled(true) }
    }

    override fun onTileRemoved() {
        knownInstalled = false
        scope.launch { setInstalled(false) }
    }

    /** On app start, ask the system whether our tile is really installed, in case an event was missed. */
    fun verifyInstalled() {
        val future = TileService.getActiveTilesAsync(appContext, appContext.mainExecutor)
        future.addListener(
            {
                val installed = try {
                    val ours = ComponentName(appContext, RivianTileService::class.java)
                    future.get().any { it.componentName == ours }
                } catch (_: ExecutionException) {
                    return@addListener
                } catch (_: InterruptedException) {
                    return@addListener
                }
                knownInstalled = installed
                scope.launch { setInstalled(installed) }
            },
            appContext.mainExecutor,
        )
    }

    private suspend fun setInstalled(installed: Boolean) {
        if (store.read().tileInstalled != installed) store.update { it.copy(tileInstalled = installed) }
        reconcile()
    }

    /** Schedules or cancels the periodic read to match the current state. Safe to call any time. */
    suspend fun reconcile() {
        val workManager = WorkManager.getInstance(appContext)
        if (SyncPolicy.shouldRun(store.read(), signedIn())) {
            val request = PeriodicWorkRequestBuilder<SnapshotSyncWorker>(SyncPolicy.PERIOD.toMinutes(), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            // KEEP: an already-scheduled read is left alone, so reconciling never resets its timer.
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            workManager.cancelUniqueWork(WORK_NAME)
        }
    }

    companion object {
        const val WORK_NAME = "snapshot_sync"
    }
}
