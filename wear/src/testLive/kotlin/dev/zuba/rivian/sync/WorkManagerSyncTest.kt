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
import dev.zuba.rivian.data.ha.InMemorySessionStore
import dev.zuba.rivian.data.ha.Session
import dev.zuba.rivian.domain.ReadIssue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The schedule that WorkManager actually ends up holding, using its test implementation. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WorkManagerSyncTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = InMemorySessionStore(Session(server = "https://ha.example.org"))
    private var signedIn = true

    @Before fun setUp() {
        val config = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    }

    private fun TestScope.sync() = WorkManagerSync(context, store, { signedIn }, this)

    private fun work(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(WorkManagerSync.WORK_NAME).get()

    private fun scheduled(): List<WorkInfo> = work().filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

    @Test fun `nothing is scheduled until a tile is installed`() = runTest {
        sync().reconcile()
        assertThat(scheduled()).isEmpty()
    }

    @Test fun `an installed tile schedules one periodic, network-constrained read`() = runTest {
        val sync = sync()
        sync.onTileActive()
        runCurrent()

        val info = scheduled().single()
        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(info.periodicityInfo!!.repeatIntervalMillis).isEqualTo(15 * 60 * 1000L)
        assertThat(store.read().tileInstalled).isTrue()
    }

    @Test fun `repeated renders and reconciles never add a second job or reset the first`() = runTest {
        val sync = sync()
        sync.onTileActive()
        runCurrent()
        val first = scheduled().single().id

        repeat(5) { sync.onTileActive() }
        repeat(3) { sync.reconcile() }
        runCurrent()

        assertThat(scheduled().single().id).isEqualTo(first)
        assertThat(work()).hasSize(1)
    }

    @Test fun `removing the tile cancels the job`() = runTest {
        val sync = sync()
        sync.onTileActive()
        runCurrent()
        sync.onTileRemoved()
        runCurrent()

        assertThat(scheduled()).isEmpty()
        assertThat(store.read().tileInstalled).isFalse()
    }

    @Test fun `the switch turns background reads off and on`() = runTest {
        val sync = sync()
        sync.onTileActive()
        runCurrent()
        assertThat(sync.isEnabled()).isTrue()

        sync.setEnabled(false)
        assertThat(scheduled()).isEmpty()
        assertThat(sync.isEnabled()).isFalse()

        sync.setEnabled(true)
        assertThat(scheduled()).hasSize(1)
    }

    @Test fun `a refused or missing sign-in cancels the job until it is fixed`() = runTest {
        val sync = sync()
        sync.onTileActive()
        runCurrent()

        store.update { it.copy(readIssue = ReadIssue.AUTH_EXPIRED) }
        sync.reconcile()
        assertThat(scheduled()).isEmpty()

        store.update { it.copy(readIssue = null) }
        sync.reconcile()
        assertThat(scheduled()).hasSize(1)

        signedIn = false
        sync.reconcile()
        assertThat(scheduled()).isEmpty()
    }

    @Test fun `disconnecting cancels the job`() = runTest {
        val sync = sync()
        sync.onTileActive()
        runCurrent()

        store.update { it.copy(server = null) }
        sync.reconcile()
        assertThat(scheduled()).isEmpty()
    }
}
