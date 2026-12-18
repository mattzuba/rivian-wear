package dev.zuba.rivian.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zuba.rivian.container
import dev.zuba.rivian.domain.ObservationKeeper

/**
 * Keeps the app alive while a command request is answered and its follow-up reads finish,
 * and brings it back to finish the reads if it was killed. It carries no input and can only
 * wait and read: the one request is made by the press that scheduled this, never from here.
 */
class ObservationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.container.coordinator.awaitObservation()
        // Never Result.retry(): a rerun could only read again, but there is nothing to gain from it.
        return Result.success()
    }
}

class WorkManagerObservationKeeper(private val context: Context) : ObservationKeeper {
    override fun keepObserving() {
        val request = OneTimeWorkRequestBuilder<ObservationWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        // One at a time: there is only ever one command in flight.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    companion object {
        const val WORK_NAME = "command_observation"
    }
}
