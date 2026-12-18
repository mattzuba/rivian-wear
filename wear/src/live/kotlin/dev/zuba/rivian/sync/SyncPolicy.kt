package dev.zuba.rivian.sync

import dev.zuba.rivian.data.ha.Session
import dev.zuba.rivian.domain.ReadIssue
import java.time.Duration

object SyncPolicy {
    /** The shortest period WorkManager allows. Best effort: the system decides the real timing. */
    val PERIOD: Duration = Duration.ofMinutes(15)

    /**
     * Background reads run only when all of these hold: a server is set up, a sign-in is
     * stored and has not been refused, our tile is in the carousel, and the user left the
     * switch on.
     */
    fun shouldRun(session: Session, signedIn: Boolean): Boolean =
        session.server != null &&
            signedIn &&
            session.tileInstalled &&
            session.syncEnabled &&
            session.readIssue != ReadIssue.AUTH_EXPIRED
}
