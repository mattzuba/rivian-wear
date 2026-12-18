package dev.zuba.rivian.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.VehicleAction
import java.security.SecureRandom
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Permission for one tap on one drawn tile element. With a [control] and [action] it allows
 * one request for that action; with neither it allows one read-only refresh.
 */
data class TapGrant(val control: ControlId?, val action: VehicleAction?, val expiresAt: Instant) {
    val isRefresh: Boolean get() = control == null || action == null

    companion object {
        fun refresh(expiresAt: Instant) = TapGrant(null, null, expiresAt)
    }
}

/**
 * One-use IDs for single-tap tile buttons. Each tile render replaces every earlier ID, and
 * an ID can be consumed at most once, so a replayed or restored click ID can never send
 * anything. A stored grant is not a queued command: nothing runs unless the tile renderer
 * delivers a fresh click carrying the matching ID.
 */
interface TapTokenStore {
    suspend fun replaceAll(grants: Map<String, TapGrant>)
    suspend fun consume(token: String, now: Instant): TapGrant?
    suspend fun clear() = replaceAll(emptyMap())

    companion object {
        private val random = SecureRandom()
        fun newToken(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}

class InMemoryTapTokenStore : TapTokenStore {
    private val mutex = Mutex()
    private var grants: Map<String, TapGrant> = emptyMap()

    override suspend fun replaceAll(grants: Map<String, TapGrant>) = mutex.withLock { this.grants = grants }

    override suspend fun consume(token: String, now: Instant): TapGrant? = mutex.withLock {
        val grant = grants[token]
        grants = grants - token
        grant?.takeIf { now.isBefore(it.expiresAt) }
    }
}

private val Context.tapTokenDataStore by preferencesDataStore(name = "tap_tokens")

/** Survives the tile process being stopped between drawing a button and the user tapping it. */
class DataStoreTapTokenStore(private val store: DataStore<Preferences>) : TapTokenStore {
    constructor(context: Context) : this(context.applicationContext.tapTokenDataStore)

    override suspend fun replaceAll(grants: Map<String, TapGrant>) {
        store.edit { prefs ->
            prefs.clear()
            grants.forEach { (token, grant) -> prefs[stringPreferencesKey(token)] = encode(grant) }
        }
    }

    override suspend fun consume(token: String, now: Instant): TapGrant? {
        var found: TapGrant? = null
        // The removal and the read happen in one atomic edit, so two deliveries of the same ID cannot both win.
        store.edit { prefs ->
            val key = stringPreferencesKey(token)
            found = prefs[key]?.let(::decode)
            prefs.remove(key)
        }
        return found?.takeIf { now.isBefore(it.expiresAt) }
    }

    private fun encode(grant: TapGrant): String =
        listOf(grant.control?.name ?: NONE, grant.action?.wire ?: NONE, grant.expiresAt.toEpochMilli().toString())
            .joinToString("|")

    private fun decode(value: String): TapGrant? {
        val parts = value.split('|')
        if (parts.size != 3) return null
        val expires = parts[2].toLongOrNull()?.let(Instant::ofEpochMilli) ?: return null
        if (parts[0] == NONE && parts[1] == NONE) return TapGrant.refresh(expires)
        // Anything unrecognized grants nothing rather than degrading into a refresh or another action.
        val control = ControlId.entries.firstOrNull { it.name == parts[0] } ?: return null
        val action = VehicleAction.fromWire(parts[1]) ?: return null
        return TapGrant(control, action, expires)
    }

    private companion object {
        const val NONE = "-"
    }
}
