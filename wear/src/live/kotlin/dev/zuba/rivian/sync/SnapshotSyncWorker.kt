package dev.zuba.rivian.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.zuba.rivian.container

/**
 * One background read of the snapshot. It can only read: there is no path from here to a
 * vehicle command. The tile redraws itself when the stored data changes.
 */
class SnapshotSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.container.repository.refresh()
        // Never "retry": a failed read is recorded as a warning, and the next period tries again.
        return Result.success()
    }
}
