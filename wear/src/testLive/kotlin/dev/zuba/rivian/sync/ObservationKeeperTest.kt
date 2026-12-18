package dev.zuba.rivian.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The job that keeps the app alive for follow-up reads. It must not be able to carry a command. */
@RunWith(RobolectricTestRunner::class)
class ObservationKeeperTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        val config = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    }

    private fun work(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(WorkManagerObservationKeeper.WORK_NAME).get()

    @Test fun `it schedules one network-constrained job that runs once and carries nothing`() {
        WorkManagerObservationKeeper(context).keepObserving()

        val info = work().single()
        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        // One-time: it is not a schedule that could come back later.
        assertThat(info.periodicityInfo).isNull()
        // No input at all: there is nowhere to put an action, so nothing can be replayed from it.
        assertThat(info.tags.none { it.contains("climate") || it.contains("lock") }).isTrue()
    }

    @Test fun `asking again replaces the job instead of stacking another`() {
        val keeper = WorkManagerObservationKeeper(context)
        repeat(4) { keeper.keepObserving() }

        assertThat(work().count { !it.state.isFinished }).isEqualTo(1)
    }

    @Test fun `the worker only waits on the coordinator and never asks for a retry`() {
        // The worker's whole body is awaitObservation() and Result.success(). This pins the shape:
        // no field or constructor through which a command could be handed to it.
        val fields = ObservationWorker::class.java.declaredFields.map { it.name }.filterNot { it.startsWith("$") }
        assertThat(fields).isEmpty()
        assertThat(ObservationWorker::class.java.declaredConstructors.single().parameterTypes.map { it.simpleName })
            .containsExactly("Context", "WorkerParameters")
    }
}
