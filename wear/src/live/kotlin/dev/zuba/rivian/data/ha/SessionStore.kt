package dev.zuba.rivian.data.ha

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.zuba.rivian.domain.ObservationStore
import dev.zuba.rivian.domain.PendingObservation
import dev.zuba.rivian.domain.ReadIssue
import dev.zuba.rivian.domain.VehicleAction
import java.time.Instant
import kotlinx.coroutines.flow.first

/** What the watch remembers between runs, apart from the sign-in itself. Nothing here is a secret. */
data class Session(
    /** The confirmed HTTPS origin, or null when not set up. */
    val server: String? = null,
    /** The last good snapshot in wire format (see [SnapshotParser.encode]). */
    val snapshotJson: String? = null,
    val lastReadAt: Instant? = null,
    val readIssue: ReadIssue? = null,
    /** The user's choice for periodic background reads. */
    val syncEnabled: Boolean = true,
    /** Whether our tile is currently in the carousel. */
    val tileInstalled: Boolean = false,
    /** The user's switch for vehicle controls on this watch. Off until they turn it on. */
    val commandsEnabled: Boolean = false,
    /** Follow-up reads owed for a request already made. Never something that can be sent. */
    val pendingObservation: PendingObservation? = null,
)

/** Keeps the observation marker with the rest of the session, so a new server or sign-out drops it. */
class SessionObservationStore(private val store: SessionStore) : ObservationStore {
    override suspend fun load(): PendingObservation? = store.read().pendingObservation
    override suspend fun save(pending: PendingObservation) { store.update { it.copy(pendingObservation = pending) } }
    override suspend fun clear() { store.update { it.copy(pendingObservation = null) } }
}

interface SessionStore {
    suspend fun read(): Session
    suspend fun update(transform: (Session) -> Session): Session
}

class InMemorySessionStore(initial: Session = Session()) : SessionStore {
    private var session = initial
    override suspend fun read(): Session = synchronized(this) { session }
    override suspend fun update(transform: (Session) -> Session): Session = synchronized(this) {
        session = transform(session)
        session
    }
}

private val Context.sessionDataStore by preferencesDataStore(name = "ha_session")

class DataStoreSessionStore(private val dataStore: DataStore<Preferences>) : SessionStore {
    constructor(context: Context) : this(context.applicationContext.sessionDataStore)

    override suspend fun read(): Session = dataStore.data.first().toSession()

    override suspend fun update(transform: (Session) -> Session): Session {
        var result = Session()
        dataStore.edit { prefs ->
            result = transform(prefs.toSession())
            prefs.clear()
            result.server?.let { prefs[SERVER] = it }
            result.snapshotJson?.let { prefs[SNAPSHOT] = it }
            result.lastReadAt?.let { prefs[LAST_READ] = it.toEpochMilli() }
            result.readIssue?.let { prefs[ISSUE] = it.name }
            prefs[SYNC] = result.syncEnabled
            prefs[TILE] = result.tileInstalled
            prefs[COMMANDS] = result.commandsEnabled
            result.pendingObservation?.let {
                prefs[PENDING_ACTION] = it.action.wire
                prefs[PENDING_SINCE] = it.dispatchedAt.toEpochMilli()
            }
        }
        return result
    }

    private fun Preferences.toSession() = Session(
        server = this[SERVER],
        snapshotJson = this[SNAPSHOT],
        lastReadAt = this[LAST_READ]?.let(Instant::ofEpochMilli),
        readIssue = this[ISSUE]?.let { name -> ReadIssue.entries.firstOrNull { it.name == name } },
        syncEnabled = this[SYNC] ?: true,
        tileInstalled = this[TILE] ?: false,
        commandsEnabled = this[COMMANDS] ?: false,
        pendingObservation = this[PENDING_ACTION]?.let(VehicleAction::fromWire)?.let { action ->
            this[PENDING_SINCE]?.let { PendingObservation(action, Instant.ofEpochMilli(it)) }
        },
    )

    private companion object {
        val SERVER = stringPreferencesKey("server")
        val SNAPSHOT = stringPreferencesKey("snapshot")
        val LAST_READ = longPreferencesKey("last_read")
        val ISSUE = stringPreferencesKey("issue")
        val SYNC = booleanPreferencesKey("sync_enabled")
        val TILE = booleanPreferencesKey("tile_installed")
        val COMMANDS = booleanPreferencesKey("commands_enabled")
        val PENDING_ACTION = stringPreferencesKey("pending_action")
        val PENDING_SINCE = longPreferencesKey("pending_since")
    }
}
