package dev.zuba.rivian.sync

import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.data.ha.Session
import dev.zuba.rivian.domain.ReadIssue
import java.time.Duration
import org.junit.Test

class SyncPolicyTest {

    private val ready = Session(server = "https://ha.example.org", syncEnabled = true, tileInstalled = true)

    @Test fun `background reads run only with a server, a sign-in, an installed tile and the switch on`() {
        assertThat(SyncPolicy.shouldRun(ready, signedIn = true)).isTrue()
        assertThat(SyncPolicy.shouldRun(ready, signedIn = false)).isFalse()
        assertThat(SyncPolicy.shouldRun(ready.copy(server = null), signedIn = true)).isFalse()
        assertThat(SyncPolicy.shouldRun(ready.copy(tileInstalled = false), signedIn = true)).isFalse()
        assertThat(SyncPolicy.shouldRun(ready.copy(syncEnabled = false), signedIn = true)).isFalse()
    }

    @Test fun `a refused sign-in stops background reads, other warnings do not`() {
        assertThat(SyncPolicy.shouldRun(ready.copy(readIssue = ReadIssue.AUTH_EXPIRED), signedIn = true)).isFalse()
        for (issue in ReadIssue.entries - ReadIssue.AUTH_EXPIRED) {
            assertThat(SyncPolicy.shouldRun(ready.copy(readIssue = issue), signedIn = true)).isTrue()
        }
    }

    @Test fun `the period is fifteen minutes`() {
        assertThat(SyncPolicy.PERIOD).isEqualTo(Duration.ofMinutes(15))
    }
}
