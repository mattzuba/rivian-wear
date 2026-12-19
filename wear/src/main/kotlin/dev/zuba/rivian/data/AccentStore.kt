package dev.zuba.rivian.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.AccentStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.appearanceDataStore by preferencesDataStore(name = "appearance")

/**
 * Kept apart from the sign-in and the demo settings, so that disconnecting or changing
 * server leaves the look of the watch alone.
 *
 * A color must never be able to stop the tile from drawing: a file that cannot be read is
 * the default accent, and a choice that cannot be written is simply not kept.
 */
class DataStoreAccentStore(private val store: DataStore<Preferences>) : AccentStore {
    constructor(context: Context) : this(context.applicationContext.appearanceDataStore)

    override val accent: Flow<Accent> = store.data
        .map { Accent.fromStored(it[ACCENT]) }
        .catch { if (it is IOException) emit(Accent.DEFAULT) else throw it }
        .distinctUntilChanged()

    override suspend fun set(accent: Accent) {
        try {
            store.edit { it[ACCENT] = accent.name }
        } catch (_: IOException) {
        }
    }

    private companion object {
        val ACCENT = stringPreferencesKey("accent")
    }
}
